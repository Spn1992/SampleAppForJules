package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal data class RestoredComposeDraft(
    val recipients: String,
    val body: String,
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
            if (savedRecipients.isNotBlank() || savedBody.isNotBlank()) {
                RestoredComposeDraft(recipients = savedRecipients, body = savedBody)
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
    ): Boolean {
        if (appMetadataDao == null && telephonyThreadRepository == null) return false
        val trimmedRecipients = recipients.trim()
        val trimmedBody = body.trim()
        withContext(ioDispatcher) {
            if (trimmedRecipients.isEmpty() && trimmedBody.isEmpty()) {
                clearInternal(lastPersistedSingleRecipient, roleHeld)
                lastPersistedSingleRecipient = null
            } else {
                upsertMetadataDraft(recipients, body)
                syncProviderDraft(roleHeld, parsedRecipients, body, trimmedBody)
            }
        }
        return trimmedRecipients.isNotEmpty() || trimmedBody.isNotEmpty()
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
        if (roleHeld && !singleRecipient.isNullOrBlank()) {
            runCatching {
                telephonyThreadRepository?.clearDraft(threadId = -1L, fallbackAddress = singleRecipient)
            }
        }
    }

    companion object {
        const val KEY_RECIPIENTS = "compose_draft_recipients"
        const val KEY_BODY = "compose_draft_body"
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
