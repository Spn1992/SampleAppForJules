package com.mysmsapp.privatesms.feature.applock

import android.provider.Telephony
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

internal data class CustodyMmsAddressInput(
    val type: Int,
    val address: String,
)

internal data class CustodyMmsPartDigestInput(
    val contentType: String,
    val fileName: String,
    val byteSize: Long,
    val payloadSha256Hex: String,
)

/**
 * Deterministic `SHA-256` message fingerprinter aligned with `restore-fingerprint:v2:sms` and
 * `restore-fingerprint:v2:mms` (`SPEC.md` Section 4.11) so active `TelephonyProvider` sync,
 * Recycle Bin tombstones, Private Vault envelopes, and `.psmsbak` restores share canonical IDs.
 */
internal object CustodyMessageFingerprinter {

    private const val DOMAIN_SMS_V2 = "restore-fingerprint:v2:sms"
    private const val DOMAIN_MMS_V2 = "restore-fingerprint:v2:mms"
    private const val DEFAULT_CONTENT_TYPE = "application/octet-stream"
    private const val MMS_ADDR_TYPE_FROM = 137

    fun normalizeSenderOrPhone(rawAddress: String, defaultCountryCallingCode: String = "+91"): String {
        val trimmed = rawAddress.trimEnd('\u0000').trim()
        if (trimmed.isEmpty()) return ""
        val hasLetters = trimmed.any { it.isLetter() }
        if (hasLetters) {
            return Normalizer.normalize(trimmed, Normalizer.Form.NFC)
                .uppercase(Locale.ROOT)
                .replace(Regex("\\s+"), "")
        }
        val digitsAndPlus = buildString(trimmed.length) {
            trimmed.forEachIndexed { idx, ch ->
                if (ch.isDigit() || (ch == '+' && idx == 0)) append(ch)
            }
        }
        if (digitsAndPlus.isEmpty()) return trimmed
        return when {
            digitsAndPlus.startsWith("+") -> digitsAndPlus
            digitsAndPlus.startsWith("00") && digitsAndPlus.length > 4 -> "+${digitsAndPlus.drop(2)}"
            digitsAndPlus.length == 10 -> "$defaultCountryCallingCode$digitsAndPlus"
            digitsAndPlus.length == 11 && digitsAndPlus.startsWith("0") ->
                "$defaultCountryCallingCode${digitsAndPlus.drop(1)}"
            else -> digitsAndPlus
        }
    }

    fun buildConversationKey(rawAddress: String): String {
        val normalized = normalizeSenderOrPhone(rawAddress)
        return if (normalized.isNotEmpty()) "conv:$normalized" else "conv:unknown"
    }

    fun fingerprintSms(
        address: String,
        timestamp: EpochMillis,
        body: String,
        messageType: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    ): String {
        val normalizedAddress = normalizeSenderOrPhone(address)
        val normalizedBody = Normalizer.normalize(body, Normalizer.Form.NFC)
        return FrameDigester(DOMAIN_SMS_V2)
            .appendField(normalizedAddress)
            .appendField(timestamp.value.toString())
            .appendField(messageType.toString())
            .appendField(normalizedBody)
            .finishHex()
    }

    fun fingerprintMms(
        timestamp: EpochMillis,
        messageBox: Int,
        messageId: String?,
        subject: String?,
        addresses: List<CustodyMmsAddressInput>,
        parts: List<CustodyMmsPartDigestInput>,
    ): String {
        val canonicalMsgId = messageId
            ?.trimEnd('\u0000')
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            ?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            .orEmpty()
        val canonicalSubject = subject
            ?.trimEnd('\u0000')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            .orEmpty()

        val normalizedAddresses = addresses
            .mapNotNull { addr ->
                val norm = normalizeSenderOrPhone(addr.address)
                if (norm.isEmpty()) null else (addr.type to norm)
            }
            .distinct()

        val hasRecipientRoles = normalizedAddresses.any { (type, _) -> type != MMS_ADDR_TYPE_FROM }
        val effectiveAddresses = if (messageBox != Telephony.Mms.MESSAGE_BOX_INBOX && hasRecipientRoles) {
            normalizedAddresses.filter { (type, _) -> type != MMS_ADDR_TYPE_FROM }
        } else {
            normalizedAddresses
        }.sortedWith(compareBy({ it.first }, { it.second }))

        val digester = FrameDigester(DOMAIN_MMS_V2)
            .appendField(timestamp.toMmsProviderSeconds().toString())
            .appendField(messageBox.toString())
            .appendField(canonicalMsgId)
            .appendField(canonicalSubject)
            .appendField(effectiveAddresses.size.toString())

        for ((type, addr) in effectiveAddresses) {
            digester.appendField(type.toString())
            digester.appendField(addr)
        }

        digester.appendField(parts.size.toString())
        for (part in parts) {
            val ct = part.contentType.trim().lowercase(Locale.ROOT).ifEmpty { DEFAULT_CONTENT_TYPE }
            val fn = part.fileName.trimEnd('\u0000').trim()
                .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                ?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
                .orEmpty()
            digester.appendField(ct)
            digester.appendField(fn)
            digester.appendField(part.byteSize.coerceAtLeast(0L).toString())
            digester.appendField(part.payloadSha256Hex.trim().lowercase(Locale.ROOT))
        }
        return digester.finishHex()
    }

    fun sha256Utf8Hex(text: String): Pair<String, Long> {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return hex to bytes.size.toLong()
    }

    private class FrameDigester(domainTag: String) {
        private val digest = MessageDigest.getInstance("SHA-256")

        init {
            appendField(domainTag)
        }

        fun appendField(value: String): FrameDigester {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            val prefix = "${bytes.size}:".toByteArray(StandardCharsets.US_ASCII)
            digest.update(prefix)
            digest.update(bytes)
            digest.update('\n'.code.toByte())
            return this
        }

        fun finishHex(): String = digest.digest().joinToString("") { "%02x".format(it) }
    }
}
