package com.mysmsapp.privatesms.core.telephony.mms

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * Parsed representation of an internal staged MMS draft attachment token persisted in encrypted
 * `app_metadata`. Never accepted from untrusted external intents via
 * [MmsDraftAttachmentCodec.isAllowedAttachmentUri].
 */
data class StagedDraftAttachmentToken(
    val attachmentUuid: String,
    val contentType: String,
    val displayName: String,
    val plaintextByteSize: Long,
    val plaintextSha256: String,
    val ciphertextSha256: String,
) {
    fun toTokenUri(): String {
        val canonicalUuid = attachmentUuid.trim().lowercase(Locale.ROOT)
        val encodedContentType = encodeQueryComponent(contentType.ifBlank { DEFAULT_CONTENT_TYPE })
        val encodedDisplayName = encodeQueryComponent(displayName.ifBlank { DEFAULT_DISPLAY_NAME })
        val safeSize = plaintextByteSize.coerceAtLeast(0L)
        val safePlaintextSha = plaintextSha256.trim().lowercase(Locale.ROOT)
        val safeCiphertextSha = ciphertextSha256.trim().lowercase(Locale.ROOT)
        return "$SCHEME://$HOST/$canonicalUuid" +
            "?$PARAM_CONTENT_TYPE=$encodedContentType" +
            "&$PARAM_DISPLAY_NAME=$encodedDisplayName" +
            "&$PARAM_SIZE_BYTES=$safeSize" +
            "&$PARAM_PLAINTEXT_SHA256=$safePlaintextSha" +
            "&$PARAM_CIPHERTEXT_SHA256=$safeCiphertextSha"
    }

    companion object {
        const val SCHEME = "privatesms-draft"
        const val HOST = "attachment"
        private const val PARAM_CONTENT_TYPE = "ct"
        private const val PARAM_DISPLAY_NAME = "dn"
        private const val PARAM_SIZE_BYTES = "sz"
        private const val PARAM_PLAINTEXT_SHA256 = "psha"
        private const val PARAM_CIPHERTEXT_SHA256 = "csha"
        private const val DEFAULT_DISPLAY_NAME = "attachment"
        private const val DEFAULT_CONTENT_TYPE = "application/octet-stream"
        private val CANONICAL_UUID_REGEX =
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

        fun parse(rawUri: String): StagedDraftAttachmentToken? {
            val trimmed = rawUri.trim()
            if (trimmed.isEmpty()) return null
            val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val uuid = extractValidatedUuid(parsed) ?: return null
            val queryParams = parseQueryParams(parsed.rawQuery.orEmpty())
            val sizeBytes = queryParams[PARAM_SIZE_BYTES]?.toLongOrNull()?.takeIf { it >= 0L } ?: return null
            val plaintextSha = queryParams[PARAM_PLAINTEXT_SHA256]?.lowercase(Locale.ROOT) ?: return null
            val ciphertextSha = queryParams[PARAM_CIPHERTEXT_SHA256]?.lowercase(Locale.ROOT) ?: return null
            if (!SHA256_HEX_REGEX.matches(plaintextSha) || !SHA256_HEX_REGEX.matches(ciphertextSha)) {
                return null
            }
            val contentType = queryParams[PARAM_CONTENT_TYPE].orEmpty().ifBlank { DEFAULT_CONTENT_TYPE }
            val displayName = queryParams[PARAM_DISPLAY_NAME].orEmpty().ifBlank { DEFAULT_DISPLAY_NAME }
            return StagedDraftAttachmentToken(
                attachmentUuid = uuid,
                contentType = contentType,
                displayName = displayName,
                plaintextByteSize = sizeBytes,
                plaintextSha256 = plaintextSha,
                ciphertextSha256 = ciphertextSha,
            )
        }

        fun extractAttachmentId(rawUri: String): String? = parse(rawUri)?.attachmentUuid

        private fun extractValidatedUuid(parsed: URI): String? {
            if (!parsed.scheme.equals(SCHEME, ignoreCase = true)) return null
            if (!parsed.host.equals(HOST, ignoreCase = true)) return null
            if (!parsed.rawUserInfo.isNullOrEmpty() || parsed.port != -1) return null
            val rawPath = parsed.rawPath.orEmpty()
            if (!rawPath.startsWith("/") || rawPath.contains("..")) return null
            val uuid = rawPath.removePrefix("/").lowercase(Locale.ROOT)
            return uuid.takeIf { CANONICAL_UUID_REGEX.matches(it) }
        }

        private fun parseQueryParams(rawQuery: String): Map<String, String> {
            if (rawQuery.isBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eqIndex = pair.indexOf('=')
                if (eqIndex <= 0) continue
                val key = decodeQueryComponent(pair.substring(0, eqIndex))
                val value = decodeQueryComponent(pair.substring(eqIndex + 1))
                result[key] = value
            }
            return result
        }

        private fun encodeQueryComponent(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

        private fun decodeQueryComponent(value: String): String =
            runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrDefault(value)
    }
}

/**
 * Shared serialization and URI allowlist validation for persisted [DraftMmsAttachment] drafts.
 * Used by both standalone compose drafts and per-thread conversation reply drafts stored in
 * encrypted `app_metadata`.
 */
object MmsDraftAttachmentCodec {
    private const val INTERNAL_APP_AUTHORITY_PREFIX = "com.mysmsapp.privatesms"
    private const val CONTACTS_AUTHORITY = "com.android.contacts"
    private const val CONTACTS_VCARD_PATH_PREFIX = "/contacts/as_vcard/"
    private const val DEFAULT_DISPLAY_NAME = "attachment"
    private const val DEFAULT_CONTENT_TYPE = "application/octet-stream"
    private const val MIN_SERIALIZED_PARTS = 4

    private val blockedSystemAuthorities: Set<String> =
        setOf(
            "sms",
            "mms",
            "mms-sms",
            "telephony",
            "carriers",
            "com.android.providers.telephony",
            "contacts",
            CONTACTS_AUTHORITY,
            "call_log",
            "voicemail",
            "settings",
            "com.android.settings",
        )

    fun isStagedDraftTokenUri(rawUri: String): Boolean = StagedDraftAttachmentToken.parse(rawUri) != null

    fun isAllowedPersistedAttachmentUri(
        rawUri: String,
        appPackageName: String? = null,
    ): Boolean = isStagedDraftTokenUri(rawUri) || isAllowedAttachmentUri(rawUri, appPackageName)

    fun isAllowedAttachmentUri(
        rawUri: String,
        appPackageName: String? = null,
    ): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return false
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "content") return false
        if (!parsed.rawUserInfo.isNullOrEmpty()) return false
        val authority =
            parsed.rawAuthority
                ?.substringBefore(':')
                ?.lowercase(Locale.ROOT)
                .orEmpty()
        if (authority.isBlank() || authority.contains('@')) return false
        val path = parsed.path.orEmpty()
        if (path.split('/').any { it == ".." }) return false
        if (isAllowedContactsVCardUri(authority, path)) return true
        if (authority in blockedSystemAuthorities) return false
        return !isInternalAppAuthority(authority, appPackageName)
    }

    fun encodeAttachments(attachments: List<DraftMmsAttachment>): String =
        attachments.joinToString("\n") { item ->
            listOf(
                urlEncode(item.uri),
                urlEncode(item.displayName),
                urlEncode(item.contentType),
                item.sizeBytes.toString(),
            ).joinToString("\t")
        }

    fun decodeAttachments(
        serialized: String,
        appPackageName: String? = null,
    ): List<DraftMmsAttachment> {
        if (serialized.isBlank()) return emptyList()
        return serialized
            .lineSequence()
            .mapNotNull { line -> decodeAttachmentLine(line, appPackageName) }
            .toList()
    }

    private fun decodeAttachmentLine(
        line: String,
        appPackageName: String?,
    ): DraftMmsAttachment? {
        if (line.isBlank()) return null
        val parts = line.split('\t')
        if (parts.size < MIN_SERIALIZED_PARTS) return null
        val uri = urlDecode(parts[0]).trim()
        if (uri.isEmpty() || !isAllowedPersistedAttachmentUri(uri, appPackageName)) return null
        val displayName = urlDecode(parts[1]).ifBlank { DEFAULT_DISPLAY_NAME }
        val contentType = urlDecode(parts[2]).ifBlank { DEFAULT_CONTENT_TYPE }
        val sizeBytes = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return DraftMmsAttachment(
            uri = uri,
            displayName = displayName,
            contentType = contentType,
            sizeBytes = sizeBytes,
        )
    }

    private fun isAllowedContactsVCardUri(
        authority: String,
        path: String,
    ): Boolean {
        if (authority != CONTACTS_AUTHORITY) return false
        if (!path.startsWith(CONTACTS_VCARD_PATH_PREFIX)) return false
        val encodedLookupKey = path.removePrefix(CONTACTS_VCARD_PATH_PREFIX)
        return encodedLookupKey.isNotBlank() && !encodedLookupKey.contains('/')
    }

    private fun isInternalAppAuthority(
        authority: String,
        appPackageName: String?,
    ): Boolean {
        if (authority == INTERNAL_APP_AUTHORITY_PREFIX || authority.startsWith("$INTERNAL_APP_AUTHORITY_PREFIX.")) {
            return true
        }
        val normalizedPkg = appPackageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return normalizedPkg.isNotEmpty() &&
            (authority == normalizedPkg || authority.startsWith("$normalizedPkg."))
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun urlDecode(value: String): String = runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrDefault(value)
}
