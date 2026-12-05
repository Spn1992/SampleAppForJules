package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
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

        val backupTimestamp = EpochMillis(1_796_485_331_456L)

        // Write MMS row to content://mms using MmsTimestampStore (truncates to 1_796_485_331L seconds)
        val mmsValues = MmsTimestampStore.buildMmsContentValues(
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
        )
        provider.insertTextPart(
            mmsId = mmsId,
            seq = 0,
            contentType = "text/plain",
            text = captionNfd, // _data is NULL -> openInputStream throws FileNotFoundException -> NFC text fallback
        )

        val providerFingerprint = context.contentResolver.query(
            ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
            null,
            null,
            null,
            null,
        )!!.use { cursor ->
            cursor.moveToFirst()
            fingerprinter.fingerprintMmsFromProvider(context.contentResolver, cursor)
        }

        // Expected backup fingerprint computed with millisecond EpochMillis (456ms sub-second offset)
        val expectedBackupFingerprint = fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                messageId = "<mms-stream-test-01@carrier.in>",
                timestamp = backupTimestamp,
                addresses = listOf(
                    MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
                    MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
                ),
                parts = listOf(
                    MmsPartDigest("text/plain", PartPayloadHasher.sha256TextNfcHex(captionNfc)),
                    MmsPartDigest("image/jpeg", PartPayloadHasher.sha256Hex(binaryAttachmentBytes)),
                ),
            ),
        )

        assertEquals(expectedBackupFingerprint, providerFingerprint)
    }

    @Test
    fun `deduplicates identical media-only MMS and preserves distinct media-only MMS in same second when IDs are blank`() {
        val imageOne = Random(101).nextBytes(12_000)
        val imageTwo = Random(202).nextBytes(12_000)

        // Existing device has media-only MMS #1 (blank MESSAGE_ID and TRANSACTION_ID)
        val mms1Uri = context.contentResolver.insert(
            Telephony.Mms.CONTENT_URI,
            MmsTimestampStore.buildMmsContentValues(date = EpochMillis(1_796_485_500_000L)),
        )!!
        val mms1Id = ContentUris.parseId(mms1Uri)
        provider.insertAddr(mms1Id, MmsAddressRole.TYPE_FROM, "+919876543210")
        provider.insertAddr(mms1Id, MmsAddressRole.TYPE_TO, "+919811122233")
        provider.insertBinaryPart(mms1Id, seq = 0, contentType = "image/png", bytes = imageOne)

        val existingDeviceFingerprints = context.contentResolver.query(
            Telephony.Mms.CONTENT_URI,
            null,
            null,
            null,
            null,
        )!!.use { cursor ->
            val set = LinkedHashSet<RestoreFingerprint>()
            while (cursor.moveToNext()) {
                set.add(fingerprinter.fingerprintMmsFromProvider(context.contentResolver, cursor))
            }
            set
        }
        assertEquals(1, existingDeviceFingerprints.size)

        // Backup archive contains both MMS #1 (at .789s) and distinct photo MMS #2 in the same second (.912s)
        val backupMms1 = MmsFingerprintInput(
            messageId = "",
            transactionId = null,
            timestamp = EpochMillis(1_796_485_500_789L),
            addresses = listOf(
                MmsAddressRole(MmsAddressRole.TYPE_FROM, "09876543210"),
                MmsAddressRole(MmsAddressRole.TYPE_TO, "09811122233"),
            ),
            parts = listOf(MmsPartDigest("image/png", PartPayloadHasher.sha256Hex(imageOne))),
        )
        val backupMms2 = MmsFingerprintInput(
            messageId = null,
            transactionId = "  ",
            timestamp = EpochMillis(1_796_485_500_912L),
            addresses = listOf(
                MmsAddressRole(MmsAddressRole.TYPE_FROM, "09876543210"),
                MmsAddressRole(MmsAddressRole.TYPE_TO, "09811122233"),
            ),
            parts = listOf(MmsPartDigest("image/png", PartPayloadHasher.sha256Hex(imageTwo))),
        )

        assertNotEquals(
            fingerprinter.fingerprintMms(backupMms1),
            fingerprinter.fingerprintMms(backupMms2),
        )

        val plan = RestoreDeduplicator(fingerprinter).planMerge(
            existingFingerprints = existingDeviceFingerprints,
            incomingItems = listOf(backupMms1, backupMms2),
        ) { fp, item -> fp.fingerprintMms(item) }

        assertEquals(listOf(backupMms2), plan.toInsert)
        assertEquals(listOf(backupMms1), plan.skippedDuplicates)
    }

    @Test
    @Config(sdk = [26])
    fun `fingerprints MMS on Android 8_0 minSdk 26 using pre-API 30 MmsUris fallback paths`() {
        val payloadBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val mmsUri = context.contentResolver.insert(
            Telephony.Mms.CONTENT_URI,
            MmsTimestampStore.buildMmsContentValues(
                date = EpochMillis(1_796_485_900_321L),
                transactionId = "tx-api26-fallback",
            ),
        )!!
        val mmsId = ContentUris.parseId(mmsUri)
        provider.insertAddr(mmsId, MmsAddressRole.TYPE_FROM, "+919876543210")
        provider.insertBinaryPart(mmsId, seq = 0, contentType = "image/png", bytes = payloadBytes)

        val providerFingerprint = context.contentResolver.query(
            ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
            null,
            null,
            null,
            null,
        )!!.use { cursor ->
            cursor.moveToFirst()
            fingerprinter.fingerprintMmsFromProvider(context.contentResolver, cursor)
        }

        val expected = fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                transactionId = "tx-api26-fallback",
                timestamp = EpochMillis(1_796_485_900_999L),
                addresses = listOf(MmsAddressRole(MmsAddressRole.TYPE_FROM, "09876543210")),
                parts = listOf(MmsPartDigest("image/png", PartPayloadHasher.sha256Hex(payloadBytes))),
            ),
        )
        assertEquals(expected, providerFingerprint)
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

        fun insertAddr(mmsId: Long, type: Int, address: String) {
            val row = ContentValues().apply {
                put(BaseColumns._ID, nextAddrId++)
                put(Telephony.Mms.Addr.MSG_ID, mmsId)
                put(Telephony.Mms.Addr.TYPE, type)
                put(Telephony.Mms.Addr.ADDRESS, address)
            }
            addrRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
        }

        fun insertBinaryPart(mmsId: Long, seq: Int, contentType: String, bytes: ByteArray): Long {
            val partId = nextPartId++
            val file = File(attachmentDir, "part_$partId.bin").apply { writeBytes(bytes) }
            val row = ContentValues().apply {
                put(BaseColumns._ID, partId)
                put(Telephony.Mms.Part.MSG_ID, mmsId)
                put(Telephony.Mms.Part.SEQ, seq)
                put(Telephony.Mms.Part.CONTENT_TYPE, contentType)
                put(Telephony.Mms.Part._DATA, file.absolutePath)
            }
            partRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
            partFilesById[partId] = file
            return partId
        }

        fun insertTextPart(mmsId: Long, seq: Int, contentType: String, text: String): Long {
            val partId = nextPartId++
            val row = ContentValues().apply {
                put(BaseColumns._ID, partId)
                put(Telephony.Mms.Part.MSG_ID, mmsId)
                put(Telephony.Mms.Part.SEQ, seq)
                put(Telephony.Mms.Part.CONTENT_TYPE, contentType)
                put(Telephony.Mms.Part.TEXT, text)
            }
            partRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
            partFilesById[partId] = null
            return partId
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextMmsId++
            val row = ContentValues(values ?: ContentValues()).apply {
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
                segments.isEmpty() -> buildCursor(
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
                        ),
                        partRowsByMms[mmsId].orEmpty(),
                    )
                }
                else -> MatrixCursor(projection ?: emptyArray())
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val segments = uri.pathSegments
            if (segments.size == 2 && segments[0] == "part") {
                val partId = segments[1].toLong()
                val file = partFilesById[partId]
                    ?: throw FileNotFoundException("No _data file for inline text part $partId")
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            throw FileNotFoundException("Unsupported URI: $uri")
        }

        private fun buildCursor(columns: Array<out String>, rows: List<ContentValues>): Cursor {
            val cursor = MatrixCursor(columns)
            for (row in rows) {
                cursor.addRow(columns.map { col -> row.get(col) }.toTypedArray())
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        companion object {
            private val DEFAULT_MMS_COLS = arrayOf(
                BaseColumns._ID,
                Telephony.Mms.DATE,
                Telephony.Mms.DATE_SENT,
                Telephony.Mms.MESSAGE_ID,
                Telephony.Mms.TRANSACTION_ID,
            )
        }
    }
}
