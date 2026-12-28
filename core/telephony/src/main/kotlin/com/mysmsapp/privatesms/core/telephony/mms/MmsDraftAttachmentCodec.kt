package com.mysmsapp.privatesms.core.telephony.mms

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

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
        if (uri.isEmpty() || !isAllowedAttachmentUri(uri, appPackageName)) return null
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
