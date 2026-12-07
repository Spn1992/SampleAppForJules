package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.database.ComposeDraftDao
import com.mysmsapp.privatesms.core.database.ComposeDraftEntity
import com.mysmsapp.privatesms.core.telephony.OutboundSmsCoordinator
import com.mysmsapp.privatesms.core.telephony.SmsIntentPayload
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

@Singleton
class ComposeDraftRepository(
    private val composeDraftDao: ComposeDraftDao,
    private val outboundSmsCoordinator: OutboundSmsCoordinator,
    private val clockEpochMillis: () -> Long = { System.currentTimeMillis() },
) {
    @Inject
    constructor(
        composeDraftDao: ComposeDraftDao,
        outboundSmsCoordinator: OutboundSmsCoordinator,
    ) : this(
        composeDraftDao = composeDraftDao,
        outboundSmsCoordinator = outboundSmsCoordinator,
        clockEpochMillis = { System.currentTimeMillis() },
    )

    fun observeAllDrafts(): Flow<List<ComposeDraftEntity>> = composeDraftDao.observeAllDrafts()

    suspend fun loadDraft(draftId: Long?): ComposeDraftEntity? {
        if (draftId != null && draftId > 0L) {
            composeDraftDao.getById(draftId)?.let { return it }
        }
        return composeDraftDao.getLatestDraft()
    }

    suspend fun saveIntentDraft(payload: SmsIntentPayload): Long {
        val now = clockEpochMillis()
        val existing = composeDraftDao.getByRecipientKey(payload.recipientKey)
        val mergedBody = if (payload.bodyText.isNotEmpty()) {
            payload.bodyText
        } else {
            existing?.bodyText.orEmpty()
        }
        val mergedRecipientsRaw = if (payload.recipientsDisplay.isNotEmpty()) {
            payload.recipientsDisplay
        } else {
            existing?.recipientsRaw.orEmpty()
        }
        val entity = ComposeDraftEntity(
            draftId = existing?.draftId ?: 0L,
            recipientKey = payload.recipientKey,
            recipientsRaw = mergedRecipientsRaw,
            bodyText = mergedBody,
            scheme = payload.scheme,
            subscriptionId = if (payload.subscriptionId >= 0) {
                payload.subscriptionId
            } else {
                existing?.subscriptionId ?: -1
            },
            createdAtEpochMillis = existing?.createdAtEpochMillis ?: now,
            updatedAtEpochMillis = now,
        )
        return composeDraftDao.insertOrReplace(entity)
    }

    suspend fun saveEditedDraft(
        existingDraftId: Long?,
        recipientsRaw: String,
        bodyText: String,
        scheme: String = "smsto",
        subscriptionId: Int = -1,
    ): Long {
        val now = clockEpochMillis()
        val recipients = splitRecipients(recipientsRaw)
        val key = if (recipients.isEmpty()) {
            "__draft_unaddressed__"
        } else {
            recipients.map { it.replace(Regex("[\\s()-]"), "").uppercase(Locale.ROOT) }
                .sorted()
                .joinToString(";")
        }
        val byKey = composeDraftDao.getByRecipientKey(key)
        val resolvedId = when {
            byKey != null -> byKey.draftId
            existingDraftId != null && existingDraftId > 0L -> existingDraftId
            else -> 0L
        }
        return composeDraftDao.insertOrReplace(
            ComposeDraftEntity(
                draftId = resolvedId,
                recipientKey = key,
                recipientsRaw = recipients.joinToString(", "),
                bodyText = bodyText,
                scheme = scheme,
                subscriptionId = subscriptionId,
                createdAtEpochMillis = byKey?.createdAtEpochMillis ?: now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    suspend fun sendDraftAndClear(
        draftId: Long?,
        recipientsRaw: String,
        bodyText: String,
        subscriptionId: Int,
    ): Boolean {
        val recipients = splitRecipients(recipientsRaw)
        if (recipients.isEmpty() || bodyText.isBlank()) return false
        val queueIds = outboundSmsCoordinator.enqueueAndSend(
            recipients = recipients,
            messageBody = bodyText,
            subscriptionId = subscriptionId,
            sourceAction = SOURCE_COMPOSE,
        )
        if (queueIds.isNotEmpty() && draftId != null && draftId > 0L) {
            composeDraftDao.deleteById(draftId)
        }
        return queueIds.isNotEmpty()
    }

    private fun splitRecipients(raw: String): List<String> =
        raw.split(';', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    companion object {
        const val SOURCE_COMPOSE = "COMPOSE"
    }
}
