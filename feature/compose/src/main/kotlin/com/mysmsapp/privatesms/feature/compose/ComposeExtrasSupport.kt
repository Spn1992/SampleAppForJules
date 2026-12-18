package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import java.net.URI
import java.util.Locale

internal sealed interface AttachmentValidationResult {
    data object Valid : AttachmentValidationResult

    data class Invalid(
        val errorText: ComposeUiText,
    ) : AttachmentValidationResult
}

internal sealed interface RecipientValidationResult {
    data object Valid : RecipientValidationResult

    data class Invalid(
        val invalidRecipients: List<String>,
        val errorText: ComposeUiText,
    ) : RecipientValidationResult
}

internal object ComposeRecipientValidator {
    private val allowedPhoneCharRegex = Regex("^[+]?[0-9\\s()\\-.*#]+$")
    private val emailRegex = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    fun isValidRecipient(token: String): Boolean {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return false
        if (emailRegex.matches(trimmed)) return true
        if (!allowedPhoneCharRegex.matches(trimmed)) return false
        val digitCount = trimmed.count { it.isDigit() }
        return digitCount >= 3
    }

    fun validate(recipients: List<String>): RecipientValidationResult {
        if (recipients.isEmpty()) {
            return RecipientValidationResult.Invalid(
                invalidRecipients = emptyList(),
                errorText = ComposeUiText.Resource(R.string.compose_recipient_empty_error),
            )
        }
        val invalid = recipients.filterNot(::isValidRecipient)
        if (invalid.isEmpty()) return RecipientValidationResult.Valid
        val preview = invalid.joinToString(", ")
        return RecipientValidationResult.Invalid(
            invalidRecipients = invalid,
            errorText = ComposeUiText.Resource(R.string.compose_recipient_invalid_error, listOf(preview)),
        )
    }
}

internal object ComposeAttachmentValidator {
    const val MAX_IMAGE_SOURCE_BYTES: Long = 25L * 1024L * 1024L

    private val exactSupportedMimes: Set<String> =
        setOf(
            "text/vcard",
            "text/x-vcard",
            "application/pdf",
        )

    private val blockedSystemAuthorities: Set<String> =
        setOf(
            "sms",
            "mms",
            "mms-sms",
            "telephony",
            "carriers",
            "com.android.providers.telephony",
            "contacts",
            "com.android.contacts",
            "call_log",
            "voicemail",
            "settings",
            "com.android.settings",
        )

    private const val INTERNAL_APP_AUTHORITY_PREFIX = "com.mysmsapp.privatesms"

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
        if (isInternalAppAuthority(authority, appPackageName)) return false
        return true
    }

    private fun isAllowedContactsVCardUri(
        authority: String,
        path: String,
    ): Boolean {
        if (authority != "com.android.contacts") return false
        val prefix = "/contacts/as_vcard/"
        if (!path.startsWith(prefix)) return false
        val encodedLookupKey = path.removePrefix(prefix)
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
        if (normalizedPkg.isNotEmpty() && (authority == normalizedPkg || authority.startsWith("$normalizedPkg."))) {
            return true
        }
        return false
    }

    fun isSupportedMimeType(contentType: String): Boolean {
        val normalized = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        return normalized.startsWith("image/") ||
            normalized.startsWith("video/") ||
            normalized.startsWith("audio/") ||
            normalized in exactSupportedMimes
    }

    fun validate(
        attachment: DraftMmsAttachment,
        maxMessageSizeBytes: Int = MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES,
        appPackageName: String? = null,
    ): AttachmentValidationResult {
        if (attachment.uri.isBlank()) {
            return AttachmentValidationResult.Invalid(
                ComposeUiText.Resource(R.string.compose_attachment_invalid_source_error),
            )
        }
        if (!isAllowedAttachmentUri(attachment.uri, appPackageName)) {
            return AttachmentValidationResult.Invalid(
                ComposeUiText.Resource(
                    R.string.compose_attachment_blocked_source_error,
                    listOf(attachment.displayName),
                ),
            )
        }
        val normalizedMime = attachment.contentType.trim().lowercase(Locale.ROOT)
        if (!isSupportedMimeType(normalizedMime)) {
            return AttachmentValidationResult.Invalid(
                ComposeUiText.Resource(
                    R.string.compose_attachment_unsupported_type_error,
                    listOf(attachment.displayName),
                ),
            )
        }
        val effectiveCarrierMax = maxMessageSizeBytes.coerceAtLeast(1).toLong()
        val sizeBytes = attachment.sizeBytes.coerceAtLeast(0L)
        if (attachment.isImage) {
            if (sizeBytes > MAX_IMAGE_SOURCE_BYTES) {
                return AttachmentValidationResult.Invalid(
                    ComposeUiText.Resource(
                        R.string.compose_attachment_image_too_large_error,
                        listOf(
                            attachment.displayName,
                            formatBytes(sizeBytes),
                            formatBytes(MAX_IMAGE_SOURCE_BYTES),
                        ),
                    ),
                )
            }
        } else if (sizeBytes > effectiveCarrierMax) {
            return AttachmentValidationResult.Invalid(
                ComposeUiText.Resource(
                    R.string.compose_attachment_mms_limit_error,
                    listOf(
                        attachment.displayName,
                        formatBytes(sizeBytes),
                        formatBytes(effectiveCarrierMax),
                    ),
                ),
            )
        }
        return AttachmentValidationResult.Valid
    }

    private fun formatBytes(bytes: Long): String {
        val oneMib = 1024L * 1024L
        return if (bytes >= oneMib) {
            String.format(Locale.getDefault(), "%.1f MB", bytes.toDouble() / oneMib.toDouble())
        } else {
            MmsDraftBudgetState.formatKiB(bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
    }
}

internal fun applyInitialComposeRouteInputs(
    viewModel: ComposeViewModel,
    uiState: ComposeUiState,
    initialRecipients: String,
    initialBody: String,
    initialAttachmentUris: List<String>,
) {
    val hasInitialText = initialRecipients.isNotEmpty() || initialBody.isNotEmpty()
    val isComposeEmpty = uiState.recipients.isEmpty() && uiState.body.isEmpty() && !uiState.isEditingScheduledSms
    if (hasInitialText && isComposeEmpty) {
        viewModel.applyDraft(initialRecipients, initialBody, initialAttachmentUris)
    } else if (initialAttachmentUris.isNotEmpty() && uiState.pendingAttachments.isEmpty()) {
        viewModel.stageSharedAttachmentUriStrings(initialAttachmentUris)
    }
}

internal fun resolveContactVCardUri(
    context: Context,
    contactUri: Uri,
): Uri? =
    runCatching {
        val lookupKey =
            context.contentResolver
                .query(
                    contactUri,
                    arrayOf(ContactsContract.Contacts.LOOKUP_KEY),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val columnIndex = cursor.getColumnIndex(ContactsContract.Contacts.LOOKUP_KEY)
                        if (columnIndex >= 0) cursor.getString(columnIndex)?.trim() else null
                    } else {
                        null
                    }
                }
        lookupKey
            ?.takeIf { it.isNotEmpty() }
            ?.let { key ->
                Uri.withAppendedPath(
                    ContactsContract.Contacts.CONTENT_VCARD_URI,
                    Uri.encode(key),
                )
            }
    }.getOrNull()
