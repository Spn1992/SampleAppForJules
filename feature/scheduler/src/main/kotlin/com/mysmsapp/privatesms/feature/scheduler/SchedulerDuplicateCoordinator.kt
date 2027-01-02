package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledMmsAttachmentStagingException
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import kotlinx.coroutines.withContext
import java.util.UUID

internal data class SchedulerStatusBannerState(
    val fallbackMessage: String,
    val statusDisplay: SchedulerStatusMessage? = null,
)

internal data class DuplicateScheduledMessageRequest(
    val sourceScheduleUuid: String,
    val scheduledForEpochMillis: Long,
    val bodyText: String?,
    val subId: Int?,
    val updateSubId: Boolean,
    val simLabel: String?,
    val nowEpochMillis: Long,
    val recurrenceRule: String?,
    val updateRecurrenceRule: Boolean,
    val recurrenceEndEpochMillis: Long?,
    val recurrenceMaxOccurrences: Int?,
    val updateRecurrenceEndRules: Boolean,
    val askBeforeSending: Boolean = false,
    val updateAskBeforeSending: Boolean = false,
)

internal data class DuplicateScheduledMessageOutcome(
    val created: ScheduledMessageWithParts,
    val missingAttachments: Boolean,
)

internal fun SchedulerViewModel.duplicateScheduledMessage(request: DuplicateScheduledMessageRequest) {
    if (request.scheduledForEpochMillis <= request.nowEpochMillis) {
        emitStatusFeedback(
            SchedulerStatusBannerState(
                fallbackMessage = appContext.getString(R.string.scheduler_status_choose_future_time),
                statusDisplay = SchedulerStatusMessage.ChooseFutureTime,
            ),
        )
        return
    }
    runAction(
        errorMessageRes = R.string.scheduler_error_duplicate,
        retry = { duplicateScheduledMessage(request.copy(nowEpochMillis = System.currentTimeMillis())) },
    ) {
        if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(request.sourceScheduleUuid)) {
            return@runAction
        }
        val outcome =
            executeDuplicateScheduledMessage(ledgerDao, radioDispatcher, dispatcherProvider, request)
                ?: error("Unable to duplicate scheduled message")
        emitStatusFeedback(buildDuplicateStatusBanner(appContext, outcome))
    }
}

private data class ResolvedDuplicateFields(
    val bodyText: String,
    val subId: Int?,
    val simLabel: String?,
    val recurrenceRule: String?,
    val recurrenceEndEpochMillis: Long?,
    val recurrenceMaxOccurrences: Int?,
    val askBeforeSending: Boolean,
)

internal fun buildDuplicateStatusBanner(
    appContext: Context,
    outcome: DuplicateScheduledMessageOutcome,
): SchedulerStatusBannerState {
    val formattedTime = TelephonyTimeFormatters.formatDateTime(outcome.created.message.scheduledForEpochMillis)
    return if (outcome.missingAttachments) {
        SchedulerStatusBannerState(
            fallbackMessage =
                appContext.getString(
                    R.string.scheduler_status_duplicated_without_attachments_format,
                    formattedTime,
                ),
            statusDisplay = SchedulerStatusMessage.DuplicatedWithoutAttachments(formattedTime),
        )
    } else {
        SchedulerStatusBannerState(
            fallbackMessage = appContext.getString(R.string.scheduler_status_duplicated_format, formattedTime),
            statusDisplay = SchedulerStatusMessage.DuplicatedFor(formattedTime),
        )
    }
}

internal suspend fun executeDuplicateScheduledMessage(
    ledgerDao: ScheduledMessageLedgerDao,
    radioDispatcher: ScheduledSmsRadioDispatcher,
    dispatcherProvider: DispatcherProvider,
    request: DuplicateScheduledMessageRequest,
): DuplicateScheduledMessageOutcome? {
    val source =
        withContext(dispatcherProvider.io) {
            ledgerDao.getWithParts(request.sourceScheduleUuid)
        } ?: return null
    val fields = resolveDuplicateFields(source.message, request)
    val created =
        if (source.message.isMms) {
            duplicateMmsMessage(radioDispatcher, source, fields, request)
        } else {
            duplicateSmsMessage(radioDispatcher, source.message, fields, request)
        } ?: return null
    val hadSourceAttachments =
        source.message.isMms && (source.message.attachmentCount > 0 || source.orderedAttachments.isNotEmpty())
    val missingAttachments = hadSourceAttachments && created.orderedAttachments.isEmpty()
    return DuplicateScheduledMessageOutcome(created = created, missingAttachments = missingAttachments)
}

private fun resolveDuplicateFields(
    sourceMessage: ScheduledMessageEntity,
    request: DuplicateScheduledMessageRequest,
): ResolvedDuplicateFields {
    val replaceEndRules = request.updateRecurrenceEndRules || request.updateRecurrenceRule
    val rawEndEpochMillis =
        if (replaceEndRules) request.recurrenceEndEpochMillis else sourceMessage.recurrenceEndEpochMillis
    val resolvedEndEpochMillis =
        rawEndEpochMillis?.takeIf { it > request.scheduledForEpochMillis }
    return ResolvedDuplicateFields(
        bodyText = request.bodyText ?: sourceMessage.bodyText,
        subId = if (request.updateSubId) request.subId else sourceMessage.subId,
        simLabel = if (request.updateSubId) request.simLabel else sourceMessage.simLabel,
        recurrenceRule = if (request.updateRecurrenceRule) request.recurrenceRule else sourceMessage.recurrenceRule,
        recurrenceEndEpochMillis = resolvedEndEpochMillis,
        recurrenceMaxOccurrences =
            if (replaceEndRules) request.recurrenceMaxOccurrences else sourceMessage.recurrenceMaxOccurrences,
        askBeforeSending =
            if (request.updateAskBeforeSending) request.askBeforeSending else sourceMessage.askBeforeSending,
    )
}

private suspend fun duplicateMmsMessage(
    radioDispatcher: ScheduledSmsRadioDispatcher,
    source: ScheduledMessageWithParts,
    fields: ResolvedDuplicateFields,
    request: DuplicateScheduledMessageRequest,
): ScheduledMessageWithParts? {
    val sourceMessage = source.message
    val recipients =
        sourceMessage
            .resolvedRecipients()
            .ifEmpty { listOf(sourceMessage.recipientAddress).filter { it.isNotBlank() } }
    if (recipients.isEmpty()) return null
    val hasPayload =
        fields.bodyText.isNotBlank() ||
            !sourceMessage.mmsSubject.isNullOrBlank() ||
            source.orderedAttachments.isNotEmpty()
    if (!hasPayload) return null
    return try {
        radioDispatcher.scheduleMmsMessage(
            scheduleUuid = UUID.randomUUID().toString(),
            conversationId = sourceMessage.conversationId,
            recipientAddresses = recipients,
            recipientDisplayName = sourceMessage.recipientDisplayName,
            bodyText = fields.bodyText,
            mmsSubject = sourceMessage.mmsSubject,
            subId = fields.subId,
            simLabel = fields.simLabel,
            scheduledForEpochMillis = request.scheduledForEpochMillis,
            nowEpochMillis = request.nowEpochMillis,
            recurrenceRule = fields.recurrenceRule,
            recurrenceEndEpochMillis = fields.recurrenceEndEpochMillis,
            recurrenceMaxOccurrences = fields.recurrenceMaxOccurrences,
            sourceStagedAttachments = source.orderedAttachments,
            askBeforeSending = fields.askBeforeSending,
        )
    } catch (_: ScheduledMmsAttachmentStagingException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private suspend fun duplicateSmsMessage(
    radioDispatcher: ScheduledSmsRadioDispatcher,
    sourceMessage: ScheduledMessageEntity,
    fields: ResolvedDuplicateFields,
    request: DuplicateScheduledMessageRequest,
): ScheduledMessageWithParts? {
    if (fields.bodyText.isBlank()) return null
    return radioDispatcher.scheduleMessage(
        scheduleUuid = UUID.randomUUID().toString(),
        conversationId = sourceMessage.conversationId,
        recipientAddress = sourceMessage.recipientAddress,
        recipientDisplayName = sourceMessage.recipientDisplayName,
        bodyText = fields.bodyText,
        subId = fields.subId,
        simLabel = fields.simLabel,
        scheduledForEpochMillis = request.scheduledForEpochMillis,
        nowEpochMillis = request.nowEpochMillis,
        recurrenceRule = fields.recurrenceRule,
        recurrenceEndEpochMillis = fields.recurrenceEndEpochMillis,
        recurrenceMaxOccurrences = fields.recurrenceMaxOccurrences,
        askBeforeSending = fields.askBeforeSending,
    )
}
