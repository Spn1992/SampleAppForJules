package com.mysmsapp.privatesms.feature.compose

import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal data class RestoredComposeDraft(
    val recipients: String,
    val body: String,
    val attachments: List<DraftMmsAttachment> = emptyList(),
    val subject: String = "",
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
    private val nowEpochMillis: () -> Long = { System.currentTimeMillis() },
    private val draftMmsAttachmentStore: DraftMmsAttachmentStore? = null,
    private val mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
) {
    private var lastPersistedSingleRecipient: String? = null
    private var lastPersistedProviderBody: String? = null

    internal fun lastMirroredProviderDraft(targetAddress: String): String? {
        val persistedRecipient = lastPersistedSingleRecipient ?: return null
        val persistedBody = lastPersistedProviderBody ?: return null
        val normalizedPersisted = SenderAddressNormalizer.DEFAULT.normalize(persistedRecipient)
        val normalizedTarget = SenderAddressNormalizer.DEFAULT.normalize(targetAddress)
        return if (normalizedPersisted.isNotEmpty() && normalizedPersisted == normalizedTarget) {
            persistedBody
        } else {
            null
        }
    }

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
                resolveRestoredAttachments(
                    dao = dao,
                    rawAttachments =
                        runCatching {
                            dao.getByKey(KEY_ATTACHMENTS)?.metadataValue
                        }.getOrNull(),
                )
            val savedSubject =
                runCatching {
                    dao.getByKey(KEY_SUBJECT)?.metadataValue
                }.getOrNull().orEmpty().let(::sanitizeMmsSubjectInput)
            val hasRestoredContent =
                savedRecipients.isNotBlank() || savedBody.isNotBlank() || savedSubject.isNotBlank()
            if (hasRestoredContent || savedAttachments.isNotEmpty()) {
                RestoredComposeDraft(
                    recipients = savedRecipients,
                    body = savedBody,
                    attachments = savedAttachments,
                    subject = savedSubject,
                )
            } else {
                null
            }
        }
    }

    @Suppress("LongParameterList")
    suspend fun persist(
        recipients: String,
        parsedRecipients: List<String>,
        body: String,
        roleHeld: Boolean,
        attachments: List<DraftMmsAttachment> = emptyList(),
        subject: String = "",
    ): Boolean {
        if (appMetadataDao == null && telephonyThreadRepository == null) return false
        val trimmedRecipients = recipients.trim()
        val trimmedBody = body.trim()
        val sanitizedSubject = sanitizeMmsSubjectInput(subject)
        val hasContent =
            trimmedRecipients.isNotEmpty() ||
                trimmedBody.isNotEmpty() ||
                attachments.isNotEmpty() ||
                sanitizedSubject.isNotBlank()
        withContext(ioDispatcher) {
            if (!hasContent) {
                clearInternal(lastPersistedSingleRecipient, roleHeld)
                lastPersistedSingleRecipient = null
                lastPersistedProviderBody = null
            } else {
                upsertMetadataDraft(recipients, body, attachments, sanitizedSubject)
                syncProviderDraft(roleHeld, parsedRecipients, body, trimmedBody)
            }
        }
        return hasContent
    }

    suspend fun clear(
        recipientSnapshot: List<String>,
        roleHeld: Boolean,
        inMemoryAttachments: List<DraftMmsAttachment> = emptyList(),
    ) {
        val singleRecipient = recipientSnapshot.singleOrNull() ?: lastPersistedSingleRecipient
        withContext(ioDispatcher) {
            clearInternal(singleRecipient, roleHeld, inMemoryAttachments)
            if (lastPersistedSingleRecipient != null && lastPersistedSingleRecipient != singleRecipient) {
                clearInternal(lastPersistedSingleRecipient, roleHeld)
            }
            lastPersistedSingleRecipient = null
            lastPersistedProviderBody = null
        }
    }

    /**
     * Clears compose-only draft metadata keys after handing off draft state to an existing
     * conversation thread. Preserves all staged attachment files referenced by
     * [retainedAttachmentUris] and never clears the target thread's provider draft.
     */
    suspend fun clearMetadataOnlyForHandoff(
        retainedAttachmentUris: Set<String>,
        inMemoryAttachments: List<DraftMmsAttachment> = emptyList(),
    ) {
        withContext(ioDispatcher) {
            val store = draftMmsAttachmentStore
            if (store != null) {
                val existingAttachments =
                    runCatching { appMetadataDao?.getByKey(KEY_ATTACHMENTS)?.metadataValue }
                        .getOrNull()
                        .orEmpty()
                        .let(::decodeAttachments)
                val orphaned =
                    (existingAttachments + inMemoryAttachments)
                        .distinctBy { it.uri }
                        .filterNot { it.uri in retainedAttachmentUris }
                if (orphaned.isNotEmpty()) {
                    store.deleteStagedAttachments(orphaned)
                }
            }
            runCatching { appMetadataDao?.deleteByKey(KEY_RECIPIENTS) }
            runCatching { appMetadataDao?.deleteByKey(KEY_BODY) }
            runCatching { appMetadataDao?.deleteByKey(KEY_ATTACHMENTS) }
            runCatching { appMetadataDao?.deleteByKey(KEY_SUBJECT) }
            lastPersistedSingleRecipient = null
            lastPersistedProviderBody = null
        }
    }

    private suspend fun resolveRestoredAttachments(
        dao: AppMetadataDao,
        rawAttachments: String?,
    ): List<DraftMmsAttachment> {
        if (rawAttachments.isNullOrBlank()) return emptyList()
        val decoded = decodeAttachments(rawAttachments)
        if (draftMmsAttachmentStore == null && mmsAttachmentUriLoader == null) {
            return decoded
        }
        val (readable, unreadable) = decoded.partition(::isRestoredAttachmentReadable)
        if (unreadable.isNotEmpty()) {
            draftMmsAttachmentStore?.deleteStagedAttachments(unreadable)
        }
        if (readable.isEmpty()) {
            runCatching { dao.deleteByKey(KEY_ATTACHMENTS) }
        }
        return readable
    }

    private fun isRestoredAttachmentReadable(attachment: DraftMmsAttachment): Boolean {
        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(attachment.uri)) {
            val store = draftMmsAttachmentStore
            if (store != null) {
                return store.isStagedTokenReadable(attachment.uri)
            }
            val parsedUri = runCatching { attachment.uri.toUri() }.getOrNull() ?: return false
            val loader = mmsAttachmentUriLoader ?: return false
            return runCatching { loader.isAttachmentReadable(parsedUri) }.getOrDefault(false)
        }
        val loader = mmsAttachmentUriLoader ?: return true
        val parsedUri = runCatching { attachment.uri.toUri() }.getOrNull() ?: return false
        return runCatching { loader.isAttachmentReadable(parsedUri) }.getOrDefault(false)
    }

    private suspend fun upsertMetadataDraft(
        recipients: String,
        body: String,
        attachments: List<DraftMmsAttachment>,
        subject: String,
    ) {
        val dao = appMetadataDao ?: return
        val now = nowEpochMillis()
        runCatching {
            dao.upsertValue(
                key = KEY_RECIPIENTS,
                value = recipients,
                nowMillis = now,
            )
            dao.upsertValue(
                key = KEY_BODY,
                value = body,
                nowMillis = now,
            )
            val existingAttachments =
                if (draftMmsAttachmentStore != null) {
                    runCatching { dao.getByKey(KEY_ATTACHMENTS)?.metadataValue }
                        .getOrNull()
                        .orEmpty()
                        .let(::decodeAttachments)
                } else {
                    emptyList()
                }
            if (attachments.isEmpty()) {
                draftMmsAttachmentStore?.deleteStagedAttachments(existingAttachments)
                dao.deleteByKey(KEY_ATTACHMENTS)
            } else {
                val retainedUris = attachments.mapTo(HashSet(attachments.size)) { it.uri }
                val removed = existingAttachments.filterNot { it.uri in retainedUris }
                draftMmsAttachmentStore?.deleteStagedAttachments(removed)
                dao.upsertValue(
                    key = KEY_ATTACHMENTS,
                    value = encodeAttachments(attachments),
                    nowMillis = now,
                )
            }
            if (subject.isBlank()) {
                dao.deleteByKey(KEY_SUBJECT)
            } else {
                dao.upsertValue(
                    key = KEY_SUBJECT,
                    value = subject,
                    nowMillis = now,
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
            lastPersistedProviderBody = body
        } else {
            val previousRecipient = lastPersistedSingleRecipient ?: return
            runCatching { repo.clearDraft(threadId = -1L, fallbackAddress = previousRecipient) }
            lastPersistedSingleRecipient = null
            lastPersistedProviderBody = null
        }
    }

    private suspend fun clearInternal(
        singleRecipient: String?,
        roleHeld: Boolean,
        inMemoryAttachments: List<DraftMmsAttachment> = emptyList(),
    ) {
        val existingRaw =
            if (draftMmsAttachmentStore != null) {
                runCatching { appMetadataDao?.getByKey(KEY_ATTACHMENTS)?.metadataValue }.getOrNull()
            } else {
                null
            }
        if (!existingRaw.isNullOrBlank()) {
            draftMmsAttachmentStore?.deleteStagedAttachments(decodeAttachments(existingRaw))
        }
        if (inMemoryAttachments.isNotEmpty()) {
            draftMmsAttachmentStore?.deleteStagedAttachments(inMemoryAttachments)
        }
        runCatching { appMetadataDao?.deleteByKey(KEY_RECIPIENTS) }
        runCatching { appMetadataDao?.deleteByKey(KEY_BODY) }
        runCatching { appMetadataDao?.deleteByKey(KEY_ATTACHMENTS) }
        runCatching { appMetadataDao?.deleteByKey(KEY_SUBJECT) }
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
        const val KEY_SUBJECT = "compose_draft_subject_v1"

        internal fun encodeAttachments(attachments: List<DraftMmsAttachment>): String =
            MmsDraftAttachmentCodec.encodeAttachments(attachments)

        internal fun decodeAttachments(serialized: String): List<DraftMmsAttachment> = MmsDraftAttachmentCodec.decodeAttachments(serialized)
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
}
