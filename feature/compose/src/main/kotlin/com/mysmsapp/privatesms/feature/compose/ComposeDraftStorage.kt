package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal data class RestoredComposeDraft(
    val recipients: String,
    val body: String,
    val attachments: List<DraftMmsAttachment> = emptyList(),
)

/**
 * Persists and restores unsent compose drafts in encrypted `app_metadata` (even before a recipient
 * is entered) and mirrors single-recipient drafts to `Telephony.Sms.MESSAGE_TYPE_DRAFT` when
 * `ROLE_SMS` is held.
 */
internal class ComposeDraftStorage(
    private val appMetadataDao: AppMetadataDao?,
    private val telephonyThreadRepository: TelephonyThreadRepository?,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private var lastPersistedSingleRecipient: String? = null

    suspend fun restore(): RestoredComposeDraft? {
        val dao = appMetadataDao ?: return null
        return withContext(ioDispatcher) {
            val savedRecipients =
                runCatching {
                    dao.getByKey(KEY_RECIPIENTS)?.metadataValue
                }.getOrNull().orEmpty()
            val savedBody =
                runCatching {
                    dao.getByKey(KEY_BODY)?.metadataValue
                }.getOrNull().orEmpty()
            val savedAttachments =
                runCatching {
                    dao.getByKey(KEY_ATTACHMENTS)?.metadataValue
                }.getOrNull().orEmpty().let(::decodeAttachments)
            if (savedRecipients.isNotBlank() || savedBody.isNotBlank() || savedAttachments.isNotEmpty()) {
                RestoredComposeDraft(
                    recipients = savedRecipients,
                    body = savedBody,
                    attachments = savedAttachments,
                )
            } else {
                null
            }
        }
    }

    suspend fun persist(
        recipients: String,
        parsedRecipients: List<String>,
        body: String,
        roleHeld: Boolean,
        attachments: List<DraftMmsAttachment> = emptyList(),
    ): Boolean {
        if (appMetadataDao == null && telephonyThreadRepository == null) return false
        val trimmedRecipients = recipients.trim()
        val trimmedBody = body.trim()
        val hasContent = trimmedRecipients.isNotEmpty() || trimmedBody.isNotEmpty() || attachments.isNotEmpty()
        withContext(ioDispatcher) {
            if (!hasContent) {
                clearInternal(lastPersistedSingleRecipient, roleHeld)
                lastPersistedSingleRecipient = null
            } else {
                upsertMetadataDraft(recipients, body, attachments)
                syncProviderDraft(roleHeld, parsedRecipients, body, trimmedBody)
            }
        }
        return hasContent
    }

    suspend fun clear(
        recipientSnapshot: List<String>,
        roleHeld: Boolean,
    ) {
        val singleRecipient = recipientSnapshot.singleOrNull() ?: lastPersistedSingleRecipient
        withContext(ioDispatcher) {
            clearInternal(singleRecipient, roleHeld)
            if (lastPersistedSingleRecipient != null && lastPersistedSingleRecipient != singleRecipient) {
                clearInternal(lastPersistedSingleRecipient, roleHeld)
            }
            lastPersistedSingleRecipient = null
        }
    }

    private suspend fun upsertMetadataDraft(
        recipients: String,
        body: String,
        attachments: List<DraftMmsAttachment>,
    ) {
        val dao = appMetadataDao ?: return
        val now = System.currentTimeMillis()
        runCatching {
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_RECIPIENTS,
                    metadataValue = recipients,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_BODY,
                    metadataValue = body,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            if (attachments.isEmpty()) {
                dao.deleteByKey(KEY_ATTACHMENTS)
            } else {
                dao.upsert(
                    AppMetadataEntity(
                        metadataKey = KEY_ATTACHMENTS,
                        metadataValue = encodeAttachments(attachments),
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }
        }
    }

    private suspend fun syncProviderDraft(
        roleHeld: Boolean,
        parsedRecipients: List<String>,
        body: String,
        trimmedBody: String,
    ) {
        val repo = telephonyThreadRepository ?: return
        if (!roleHeld) return
        val singleRecipient = parsedRecipients.singleOrNull()
        if (singleRecipient != null && trimmedBody.isNotEmpty()) {
            val previousRecipient = lastPersistedSingleRecipient
            if (previousRecipient != null && previousRecipient != singleRecipient) {
                runCatching { repo.clearDraft(threadId = -1L, fallbackAddress = previousRecipient) }
            }
            runCatching {
                repo.saveDraft(threadId = -1L, address = singleRecipient, body = body)
            }
            lastPersistedSingleRecipient = singleRecipient
        } else {
            val previousRecipient = lastPersistedSingleRecipient ?: return
            runCatching { repo.clearDraft(threadId = -1L, fallbackAddress = previousRecipient) }
            lastPersistedSingleRecipient = null
        }
    }

    private suspend fun clearInternal(
        singleRecipient: String?,
        roleHeld: Boolean,
    ) {
        runCatching { appMetadataDao?.deleteByKey(KEY_RECIPIENTS) }
        runCatching { appMetadataDao?.deleteByKey(KEY_BODY) }
        runCatching { appMetadataDao?.deleteByKey(KEY_ATTACHMENTS) }
        if (roleHeld && !singleRecipient.isNullOrBlank()) {
            runCatching {
                telephonyThreadRepository?.clearDraft(threadId = -1L, fallbackAddress = singleRecipient)
            }
        }
    }

    companion object {
        const val KEY_RECIPIENTS = "compose_draft_recipients"
        const val KEY_BODY = "compose_draft_body"
        const val KEY_ATTACHMENTS = "compose_draft_attachments_v1"

        internal fun encodeAttachments(attachments: List<DraftMmsAttachment>): String =
            attachments.joinToString("\n") { item ->
                listOf(
                    urlEncode(item.uri),
                    urlEncode(item.displayName),
                    urlEncode(item.contentType),
                    item.sizeBytes.toString(),
                ).joinToString("\t")
            }

        internal fun decodeAttachments(serialized: String): List<DraftMmsAttachment> {
            if (serialized.isBlank()) return emptyList()
            return serialized.lineSequence().mapNotNull(::decodeAttachmentLine).toList()
        }

        private fun decodeAttachmentLine(line: String): DraftMmsAttachment? {
            if (line.isBlank()) return null
            val parts = line.split('\t')
            if (parts.size < 4) return null
            val uri = urlDecode(parts[0]).trim()
            if (uri.isEmpty() || !ComposeAttachmentValidator.isAllowedAttachmentUri(uri)) return null
            val displayName = urlDecode(parts[1]).ifBlank { "attachment" }
            val contentType = urlDecode(parts[2]).ifBlank { "application/octet-stream" }
            val sizeBytes = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            return DraftMmsAttachment(
                uri = uri,
                displayName = displayName,
                contentType = contentType,
                sizeBytes = sizeBytes,
            )
        }

        private fun urlEncode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())

        private fun urlDecode(value: String): String =
            runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
    }
}

internal object ComposeRecipientHelpers {
    fun activeRecipientToken(recipientsText: String): String {
        val lastDelimiter = recipientsText.lastIndexOfAny(charArrayOf(',', ';'))
        val tail =
            if (lastDelimiter >= 0) {
                recipientsText.substring(lastDelimiter + 1)
            } else {
                recipientsText
            }
        return tail.trim()
    }

    fun mergeRecipientNumber(
        currentRecipients: String,
        newNumber: String,
        replaceTrailingToken: Boolean,
    ): String {
        val cleanedNew = newNumber.trim()
        if (cleanedNew.isEmpty()) return currentRecipients
        val existingTokens =
            currentRecipients
                .split(',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toMutableList()

        if (replaceTrailingToken && existingTokens.isNotEmpty()) {
            existingTokens.removeAt(existingTokens.lastIndex)
        }

        val normalizedNew = normalizeRecipientForDedupe(cleanedNew)
        val alreadyPresent = existingTokens.any { normalizeRecipientForDedupe(it) == normalizedNew }
        if (!alreadyPresent) {
            existingTokens += cleanedNew
        }
        return existingTokens.joinToString(", ")
    }

    private fun normalizeRecipientForDedupe(value: String): String {
        val digits = value.filter { it.isDigit() }
        return if (digits.length >= 7) digits.takeLast(10) else value.trim().lowercase(java.util.Locale.ROOT)
    }
}
