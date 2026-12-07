package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.database.Cursor
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.readMmsDate
import com.mysmsapp.privatesms.core.telephony.readSmsDate
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Computes deterministic, domain-separated, length-prefixed `SHA-256` [RestoreFingerprint] digests
 * for SMS and MMS messages:
 *
 * - **SMS (`restore-fingerprint:v1:sms`)**:
 *   Hashes normalized E.164 number or sender header, millisecond [EpochMillis.value], and Unicode
 *   NFC body text.
 * - **MMS (`restore-fingerprint:v1:mms`)**:
 *   Hashes `Mms.MESSAGE_ID` (or `Mms.TRANSACTION_ID` when `MESSAGE_ID` is absent/blank, or empty
 *   fallback when both are blank), whole-second `timestampSeconds` (`epochMillis.value / 1000L`),
 *   sorted deduplicated `Telephony.Mms.Addr` `(type, normalizedAddress)` roles, and ordered
 *   `Telephony.Mms.Part` `(contentType, sha256(payload))` digests.
 */
@Singleton
class RestoreFingerprinter @Inject constructor(
    private val addressNormalizer: SenderAddressNormalizer,
) {
    constructor() : this(SenderAddressNormalizer())

    fun fingerprintSms(
        address: String,
        timestamp: EpochMillis,
        body: String,
    ): RestoreFingerprint = fingerprintSms(
        SmsFingerprintInput(
            address = address,
            timestamp = timestamp,
            body = body,
        ),
    )

    fun fingerprintSms(input: SmsFingerprintInput): RestoreFingerprint {
        val normalizedAddress = addressNormalizer.normalize(input.address)
        val normalizedBody = Normalizer.normalize(input.body, Normalizer.Form.NFC)

        val frame = CanonicalFrameDigester(DOMAIN_SMS_V1)
            .appendField(normalizedAddress)
            .appendField(input.timestamp.value.toString())
            .appendField(normalizedBody)

        return RestoreFingerprint(frame.finishHex())
    }

    fun fingerprintMms(input: MmsFingerprintInput): RestoreFingerprint {
        val canonicalMessageId = resolveCanonicalMessageId(
            messageId = input.messageId,
            transactionId = input.transactionId,
        )
        val timestampSeconds = input.timestamp.toMmsProviderSeconds()

        val sortedAddresses = input.addresses
            .mapNotNull { role ->
                val normalizedAddr = addressNormalizer.normalize(role.address)
                if (normalizedAddr.isEmpty()) {
                    null
                } else {
                    role.type to normalizedAddr
                }
            }
            .distinct()
            .sortedWith(compareBy({ it.first }, { it.second }))

        val orderedParts = input.parts.map { part ->
            val normalizedContentType = part.contentType
                .trim()
                .lowercase(Locale.ROOT)
                .ifEmpty { DEFAULT_CONTENT_TYPE }
            val normalizedDigest = part.payloadSha256Hex
                .trim()
                .lowercase(Locale.ROOT)
            require(
                normalizedDigest.length == RestoreFingerprint.SHA256_HEX_LENGTH &&
                    normalizedDigest.all { it in '0'..'9' || it in 'a'..'f' },
            ) {
                "Part payload digest must be a 64-character hex SHA-256 string"
            }
            normalizedContentType to normalizedDigest
        }

        val frame = CanonicalFrameDigester(DOMAIN_MMS_V1)
            .appendField(canonicalMessageId)
            .appendField(timestampSeconds.toString())
            .appendField(sortedAddresses.size.toString())

        for ((type, normalizedAddress) in sortedAddresses) {
            frame.appendField(type.toString())
            frame.appendField(normalizedAddress)
        }

        frame.appendField(orderedParts.size.toString())
        for ((contentType, payloadDigest) in orderedParts) {
            frame.appendField(contentType)
            frame.appendField(payloadDigest)
        }

        return RestoreFingerprint(frame.finishHex())
    }

    /**
     * Computes an SMS [RestoreFingerprint] directly from a `content://sms` [Cursor] positioned on a row.
     */
    fun fingerprintSmsCursorRow(cursor: Cursor): RestoreFingerprint {
        val address = cursor.readStringOrEmpty(Telephony.Sms.ADDRESS)
        val timestamp = cursor.readSmsDate()
        val body = cursor.readStringOrEmpty(Telephony.Sms.BODY)
        return fingerprintSms(address = address, timestamp = timestamp, body = body)
    }

    /**
     * Computes an MMS [RestoreFingerprint] from a `content://mms` [Cursor] positioned on a row,
     * querying its `Telephony.Mms.Addr` and `Telephony.Mms.Part` child tables and streaming binary
     * part payloads through [ContentResolver.openInputStream] into SHA-256.
     */
    fun fingerprintMmsFromProvider(
        contentResolver: ContentResolver,
        mmsCursor: Cursor,
    ): RestoreFingerprint {
        val mmsId = mmsCursor.getLong(mmsCursor.getColumnIndexOrThrow(BaseColumns._ID))
        val timestamp = mmsCursor.readMmsDate()
        val messageId = mmsCursor.readNullableString(Telephony.Mms.MESSAGE_ID)
        val transactionId = mmsCursor.readNullableString(Telephony.Mms.TRANSACTION_ID)

        val addresses = queryMmsAddresses(contentResolver, mmsId)
        val parts = queryAndHashMmsParts(contentResolver, mmsId)

        return fingerprintMms(
            MmsFingerprintInput(
                messageId = messageId,
                transactionId = transactionId,
                timestamp = timestamp,
                addresses = addresses,
                parts = parts,
            ),
        )
    }

    private fun queryMmsAddresses(
        contentResolver: ContentResolver,
        mmsId: Long,
    ): List<MmsAddressRole> {
        val addrUri = MmsUris.addrUriForMessage(mmsId)
        return contentResolver.query(addrUri, ADDR_PROJECTION, null, null, null)?.use { cursor ->
            val results = ArrayList<MmsAddressRole>(cursor.count.coerceAtLeast(0))
            while (cursor.moveToNext()) {
                val type = cursor.readIntOrZero(Telephony.Mms.Addr.TYPE)
                val address = cursor.readStringOrEmpty(Telephony.Mms.Addr.ADDRESS)
                if (address.isNotBlank()) {
                    results.add(MmsAddressRole(type = type, address = address))
                }
            }
            results
        } ?: emptyList()
    }

    private fun queryAndHashMmsParts(
        contentResolver: ContentResolver,
        mmsId: Long,
    ): List<MmsPartDigest> {
        val partUriForMessage = MmsUris.partUriForMessage(mmsId)
        return contentResolver.query(
            partUriForMessage,
            PART_PROJECTION,
            null,
            null,
            PART_ORDER_BY,
        )?.use { cursor ->
            val rawRows = ArrayList<RawPartRow>(cursor.count.coerceAtLeast(0))
            while (cursor.moveToNext()) {
                val partId = cursor.getLong(cursor.getColumnIndexOrThrow(BaseColumns._ID))
                val seq = cursor.readIntOrZero(Telephony.Mms.Part.SEQ)
                val contentType = cursor.readNullableString(Telephony.Mms.Part.CONTENT_TYPE)
                    ?: DEFAULT_CONTENT_TYPE
                val inlineText = cursor.readNullableString(Telephony.Mms.Part.TEXT)
                rawRows.add(
                    RawPartRow(
                        id = partId,
                        seq = seq,
                        contentType = contentType,
                        inlineText = inlineText,
                    ),
                )
            }

            // Enforce deterministic (SEQ ASC, _ID ASC) ordering even if a mocked/custom provider
            // ignores the SQL ORDER BY clause.
            rawRows
                .sortedWith(compareBy<RawPartRow>({ it.seq }, { it.id }))
                .map { row ->
                    val singlePartUri = MmsUris.singlePartUri(row.id)
                    val digestHex = PartPayloadHasher.hashMmsPartPayload(
                        contentResolver = contentResolver,
                        partUri = singlePartUri,
                        inlineText = row.inlineText,
                    )
                    MmsPartDigest(
                        contentType = row.contentType,
                        payloadSha256Hex = digestHex,
                    )
                }
        } ?: emptyList()
    }

    companion object {
        const val DOMAIN_SMS_V1: String = "restore-fingerprint:v1:sms"
        const val DOMAIN_MMS_V1: String = "restore-fingerprint:v1:mms"
        private const val DEFAULT_CONTENT_TYPE: String = "application/octet-stream"
        private const val PART_ORDER_BY: String =
            "${Telephony.Mms.Part.SEQ} ASC, ${BaseColumns._ID} ASC"

        private val ADDR_PROJECTION = arrayOf(
            Telephony.Mms.Addr.TYPE,
            Telephony.Mms.Addr.ADDRESS,
        )

        private val PART_PROJECTION = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.Part.SEQ,
            Telephony.Mms.Part.CONTENT_TYPE,
            Telephony.Mms.Part.TEXT,
        )

        /**
         * Selects `Mms.MESSAGE_ID` when non-blank, else `Mms.TRANSACTION_ID` when non-blank,
         * else `""` (triggering deterministic fallback to timestamp, addresses, and part digests).
         */
        internal fun resolveCanonicalMessageId(
            messageId: String?,
            transactionId: String?,
        ): String {
            val primary = messageId?.trim()?.takeIf { it.isNotEmpty() }
                ?: transactionId?.trim()?.takeIf { it.isNotEmpty() }
                ?: return ""
            return Normalizer.normalize(primary, Normalizer.Form.NFC)
        }
    }
}

private data class RawPartRow(
    val id: Long,
    val seq: Int,
    val contentType: String,
    val inlineText: String?,
)

/**
 * Bijective length-prefixed UTF-8 framing into `SHA-256`:
 * `<byteLen>:<utf8Bytes>\n` for the domain tag and every subsequent field, preventing field-boundary
 * ambiguity regardless of punctuation, newlines, or arbitrary Unicode characters in message text.
 */
private class CanonicalFrameDigester(domainTag: String) {
    private val digest: MessageDigest = MessageDigest.getInstance("SHA-256")

    init {
        appendField(domainTag)
    }

    fun appendField(value: String): CanonicalFrameDigester {
        val valueBytes = value.toByteArray(StandardCharsets.UTF_8)
        val prefixBytes = "${valueBytes.size}:".toByteArray(StandardCharsets.US_ASCII)
        digest.update(prefixBytes)
        digest.update(valueBytes)
        digest.update(NEWLINE_BYTE)
        return this
    }

    fun finishHex(): String = digest.digest().toLowercaseHex()

    companion object {
        private const val NEWLINE_BYTE: Byte = '\n'.code.toByte()
    }
}

private fun Cursor.readNullableString(columnName: String): String? {
    val index = getColumnIndex(columnName)
    if (index < 0 || isNull(index)) {
        return null
    }
    return getString(index)
}

private fun Cursor.readStringOrEmpty(columnName: String): String =
    readNullableString(columnName).orEmpty()

private fun Cursor.readIntOrZero(columnName: String): Int {
    val index = getColumnIndex(columnName)
    if (index < 0 || isNull(index)) {
        return 0
    }
    return getInt(index)
}
