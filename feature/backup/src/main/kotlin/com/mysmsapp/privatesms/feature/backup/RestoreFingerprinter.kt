package com.mysmsapp.privatesms.feature.backup

import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * Computes deterministic, domain-separated, length-prefixed `SHA-256` [RestoreFingerprint] digests
 * for SMS and MMS messages:
 *
 * - **SMS (`restore-fingerprint:v2:sms`)**:
 *   Hashes normalized E.164 number / short code / sender header, millisecond [EpochMillis.value],
 *   direction/box `Telephony.Sms.TYPE`, and Unicode NFC body text so self-messages (`INBOX` vs
 *   `SENT`) never collide.
 * - **MMS (`restore-fingerprint:v2:mms`)**:
 *   Hashes whole-second `timestampSeconds` (`epochMillis.value / 1000L`), `Telephony.Mms.MESSAGE_BOX`,
 *   canonical `Mms.MESSAGE_ID` (ignoring ephemeral `SendReq` `Mms.TRANSACTION_ID` and literal `"null"`),
 *   decoded Unicode NFC `Mms.SUBJECT`, sorted deduplicated `Telephony.Mms.Addr` `(type, normalizedAddress)`
 *   roles (omitting `TYPE_FROM` on non-inbox MMS rows when recipient roles exist), and ordered
 *   `Telephony.Mms.Part` `(contentType, coalescedFileName, canonicalByteSize, sha256(payload))` digests.
 */
class RestoreFingerprinter(
    private val addressNormalizer: SenderAddressNormalizer = SenderAddressNormalizer(),
) {
    fun fingerprintSms(
        address: String,
        timestamp: EpochMillis,
        body: String,
        messageType: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    ): RestoreFingerprint =
        fingerprintSms(
            SmsFingerprintInput(
                address = address,
                timestamp = timestamp,
                body = body,
                messageType = messageType,
            ),
        )

    fun fingerprintSms(input: SmsFingerprintInput): RestoreFingerprint {
        val normalizedAddress = addressNormalizer.normalize(input.address)
        val normalizedBody = Normalizer.normalize(input.body, Normalizer.Form.NFC)

        val frame =
            CanonicalFrameDigester(DOMAIN_SMS_V2)
                .appendField(normalizedAddress)
                .appendField(input.timestamp.value.toString())
                .appendField(input.messageType.toString())
                .appendField(normalizedBody)

        return RestoreFingerprint(frame.finishHex())
    }

    fun fingerprintMms(input: MmsFingerprintInput): RestoreFingerprint {
        val canonicalMessageId = resolveCanonicalMessageId(input.messageId)
        val timestampSeconds = input.timestamp.toMmsProviderSeconds()
        val canonicalSubject = normalizeMmsSubject(input.subject)
        val sortedAddresses = canonicalizeMmsAddresses(input.messageBox, input.addresses)

        val orderedParts =
            input.parts.map { part ->
                val normalizedContentType = normalizePartContentType(part.contentType)
                val normalizedFileName = normalizePartFileName(part.fileName)
                require(part.byteSize >= 0L) {
                    "Part byteSize must be non-negative (got ${part.byteSize})"
                }
                val normalizedDigest =
                    part.payloadSha256Hex
                        .trim()
                        .lowercase(Locale.ROOT)
                require(
                    normalizedDigest.length == RestoreFingerprint.SHA256_HEX_LENGTH &&
                        normalizedDigest.all { it in '0'..'9' || it in 'a'..'f' },
                ) {
                    "Part payload digest must be a 64-character hex SHA-256 string"
                }
                CanonicalPartEntry(
                    contentType = normalizedContentType,
                    fileName = normalizedFileName,
                    byteSize = part.byteSize,
                    payloadDigest = normalizedDigest,
                )
            }

        val frame =
            CanonicalFrameDigester(DOMAIN_MMS_V2)
                .appendField(timestampSeconds.toString())
                .appendField(input.messageBox.toString())
                .appendField(canonicalMessageId)
                .appendField(canonicalSubject)
                .appendField(sortedAddresses.size.toString())

        for ((type, normalizedAddress) in sortedAddresses) {
            frame.appendField(type.toString())
            frame.appendField(normalizedAddress)
        }

        frame.appendField(orderedParts.size.toString())
        for (part in orderedParts) {
            frame.appendField(part.contentType)
            frame.appendField(part.fileName)
            frame.appendField(part.byteSize.toString())
            frame.appendField(part.payloadDigest)
        }

        return RestoreFingerprint(frame.finishHex())
    }

    /**
     * Computes a deterministic coarse metadata-only MMS key (`restore-fingerprint:v2:mms-meta`)
     * using the exact same timestamp, message-box, canonical `MESSAGE_ID`, subject, participant
     * address, and part `(contentType, fileName)` normalization as [fingerprintMms], without
     * streaming or hashing binary attachment payloads.
     */
    fun mmsMetadataKey(input: MmsMetadataKeyInput): String {
        val canonicalMessageId = resolveCanonicalMessageId(input.messageId)
        val timestampSeconds = input.timestamp.toMmsProviderSeconds()
        val canonicalSubject = normalizeMmsSubject(input.subject)
        val sortedAddresses = canonicalizeMmsAddresses(input.messageBox, input.addresses)

        val frame =
            CanonicalFrameDigester(DOMAIN_MMS_META_V2)
                .appendField(timestampSeconds.toString())
                .appendField(input.messageBox.toString())
                .appendField(canonicalMessageId)
                .appendField(canonicalSubject)
                .appendField(sortedAddresses.size.toString())

        for ((type, normalizedAddress) in sortedAddresses) {
            frame.appendField(type.toString())
            frame.appendField(normalizedAddress)
        }

        frame.appendField(input.parts.size.toString())
        for (part in input.parts) {
            frame.appendField(normalizePartContentType(part.contentType))
            frame.appendField(normalizePartFileName(part.fileName))
        }

        return frame.finishHex()
    }

    private fun canonicalizeMmsAddresses(
        messageBox: Int,
        addresses: List<MmsAddressRole>,
    ): List<Pair<Int, String>> {
        val normalizedAddresses =
            addresses
                .mapNotNull { role ->
                    val normalizedAddr = addressNormalizer.normalize(role.address)
                    if (normalizedAddr.isEmpty()) {
                        null
                    } else {
                        role.type to normalizedAddr
                    }
                }.distinct()

        val hasRecipientRoles =
            normalizedAddresses.any { (type, _) ->
                type != MmsAddressRole.TYPE_FROM
            }
        val effectiveAddresses =
            if (messageBox != Telephony.Mms.MESSAGE_BOX_INBOX && hasRecipientRoles) {
                normalizedAddresses.filter { (type, _) -> type != MmsAddressRole.TYPE_FROM }
            } else {
                normalizedAddresses
            }
        return effectiveAddresses.sortedWith(compareBy({ it.first }, { it.second }))
    }

    private fun normalizePartContentType(contentType: String): String =
        contentType
            .trim()
            .lowercase(Locale.ROOT)
            .ifEmpty { DEFAULT_CONTENT_TYPE }

    companion object {
        const val DOMAIN_SMS_V2: String = "restore-fingerprint:v2:sms"
        const val DOMAIN_MMS_V2: String = "restore-fingerprint:v2:mms"
        const val DOMAIN_MMS_META_V2: String = "restore-fingerprint:v2:mms-meta"
        private const val DEFAULT_CONTENT_TYPE: String = "application/octet-stream"

        /**
         * Normalizes `Mms.MESSAGE_ID` to NFC when present and non-blank, treating literal `"null"`
         * as `""` and ignoring ephemeral `Mms.TRANSACTION_ID` values from outgoing `SendReq` PDUs.
         */
        internal fun resolveCanonicalMessageId(messageId: String?): String {
            val trimmed =
                messageId
                    ?.trimEnd('\u0000')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                    ?: return ""
            return Normalizer.normalize(trimmed, Normalizer.Form.NFC)
        }

        internal fun normalizePartFileName(rawName: String?): String {
            val trimmed =
                rawName
                    ?.trimEnd('\u0000')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                    ?: return ""
            return Normalizer.normalize(trimmed, Normalizer.Form.NFC)
        }

        internal fun coalescePartFileName(
            fileName: String?,
            name: String?,
            contentLocation: String?,
        ): String {
            val fn = normalizePartFileName(fileName)
            if (fn.isNotEmpty()) return fn
            val nm = normalizePartFileName(name)
            if (nm.isNotEmpty()) return nm
            return normalizePartFileName(contentLocation)
        }

        internal fun normalizeMmsSubject(subject: String?): String {
            val trimmed =
                subject
                    ?.trimEnd('\u0000')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return ""
            return Normalizer.normalize(trimmed, Normalizer.Form.NFC)
        }

        /**
         * Decodes `Telephony.Mms.SUBJECT` according to `Telephony.Mms.SUBJECT_CHARSET` (IANA MIBenum)
         * when AOSP `PduPersister` stored raw PDU bytes wrapped as an `ISO-8859-1` string, while
         * preserving already-decoded Java Unicode strings, and normalizes to Unicode NFC.
         */
        internal fun decodeMmsSubject(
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
            return normalizeMmsSubject(decoded)
        }

        private fun mibEnumToCharset(mibEnum: Int): Charset? =
            when (mibEnum) {
                3 -> StandardCharsets.US_ASCII
                4 -> StandardCharsets.ISO_8859_1
                106 -> StandardCharsets.UTF_8
                1000, 1013 -> StandardCharsets.UTF_16BE
                1014 -> StandardCharsets.UTF_16LE
                1015 -> StandardCharsets.UTF_16
                in 5..12 -> runCatching { Charset.forName("ISO-8859-${mibEnum - 3}") }.getOrNull()
                17 -> runCatching { Charset.forName("Shift_JIS") }.getOrNull()
                18 -> runCatching { Charset.forName("EUC-JP") }.getOrNull()
                38 -> runCatching { Charset.forName("EUC-KR") }.getOrNull()
                113 -> runCatching { Charset.forName("GBK") }.getOrNull()
                114 -> runCatching { Charset.forName("GB18030") }.getOrNull()
                2025 -> runCatching { Charset.forName("GB2312") }.getOrNull()
                2026 -> runCatching { Charset.forName("Big5") }.getOrNull()
                else -> null
            }
    }
}

private data class CanonicalPartEntry(
    val contentType: String,
    val fileName: String,
    val byteSize: Long,
    val payloadDigest: String,
)

/**
 * Bijective length-prefixed UTF-8 framing into `SHA-256`:
 * `<byteLen>:<utf8Bytes>\n` for the domain tag and every subsequent field, preventing field-boundary
 * ambiguity regardless of punctuation, newlines, or arbitrary Unicode characters in message text.
 */
private class CanonicalFrameDigester(
    domainTag: String,
) {
    private val digest: MessageDigest = THREAD_LOCAL_SHA256.get()!!.apply { reset() }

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
        private val THREAD_LOCAL_SHA256: ThreadLocal<MessageDigest> =
            ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
    }
}
