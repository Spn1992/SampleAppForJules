package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSnapshot
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExtractedReminderRequest
import com.mysmsapp.privatesms.intelligence.extractors.DeliveryReminderReconciler
import com.mysmsapp.privatesms.intelligence.extractors.DeliverySmsCandidate
import com.mysmsapp.privatesms.intelligence.extractors.ExtractedSmartCard
import com.mysmsapp.privatesms.intelligence.extractors.ExtractionConfidence
import com.mysmsapp.privatesms.intelligence.extractors.OpenDeliveryReminderCandidate
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardCategory
import kotlinx.coroutines.CancellationException
import java.util.UUID

internal fun buildExtractedReminderRequest(
    extracted: ExtractedSmartCard,
    sourceMessageTimestampEpochMillis: Long,
): ExtractedReminderRequest {
    val idSeed =
        if (
            extracted.category == SmartCardCategory.PACKAGE_DELIVERY &&
            !extracted.shipmentGroupingKey.isNullOrBlank()
        ) {
            "privatesms:smart-card:shipment:${extracted.shipmentGroupingKey}"
        } else {
            "privatesms:smart-card:${extracted.sourceSmsId}:${extracted.category.name}"
        }
    val status =
        when (extracted.confidence) {
            ExtractionConfidence.HIGH -> ReminderStatus.ACTIVE
            ExtractionConfidence.MEDIUM -> ReminderStatus.SUGGESTED
        }
    return ExtractedReminderRequest(
        reminderId = UUID.nameUUIDFromBytes(idSeed.toByteArray()).toString(),
        sourceMessageId = extracted.sourceMessageNumericId,
        reminderType = extracted.reminderType,
        title = extracted.title,
        providerName = extracted.providerName,
        eventEpochMillis = extracted.eventEpochMillis,
        triggerEpochMillisList = extracted.alertTriggerEpochMillis,
        amountPaise = extracted.amountPaise,
        referenceCode = extracted.referenceCode,
        status = status,
        sourceMessageTimestampEpochMillis = sourceMessageTimestampEpochMillis,
        deliveryStage = extracted.deliveryStage,
    )
}

@Suppress("LongParameterList")
internal suspend fun reconcileDeliveredPackageReminders(
    coordinator: DirectBootScheduleCoordinator?,
    offlinePassbookRepository: OfflinePassbookRepository,
    deliveryReminderReconciler: DeliveryReminderReconciler,
    evaluated: List<EvaluatedSmsMessage>,
    nowMs: Long,
    blockRuleMatcher: BlockRuleMatcher? = null,
    blockRuleSnapshot: CompiledBlockRuleSnapshot = CompiledBlockRuleSnapshot.EMPTY,
) {
    if (coordinator == null || evaluated.isEmpty()) return
    val smsCandidates =
        toDeliverySmsCandidates(
            evaluated = evaluated,
            blockRuleMatcher = blockRuleMatcher,
            blockRuleSnapshot = blockRuleSnapshot,
        )
    if (smsCandidates.isEmpty()) return
    val confirmations = deliveryReminderReconciler.parseDeliveredConfirmations(smsCandidates)
    if (confirmations.isEmpty()) return
    runCatching {
        val openDeliveryEntities = coordinator.getOpenDeliveryRemindersForReconciliation()
        if (openDeliveryEntities.isEmpty()) return@runCatching
        val deliverySmsTimestampsById =
            loadReminderSourceSmsTimestamps(offlinePassbookRepository, openDeliveryEntities)
        val candidates = buildOpenDeliveryReminderCandidates(openDeliveryEntities, deliverySmsTimestampsById)
        val matches =
            deliveryReminderReconciler.reconcileParsed(
                openReminders = candidates,
                confirmations = confirmations,
            )
        if (matches.isNotEmpty()) {
            coordinator.completeAutoReconciledDeliveries(
                reminderIds = matches.map { it.reminderId },
                nowEpochMillis = nowMs,
            )
        }
    }.onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }
}

private suspend fun loadReminderSourceSmsTimestamps(
    offlinePassbookRepository: OfflinePassbookRepository,
    entities: List<ReminderEntity>,
): Map<String, Long> {
    val smsIds =
        entities
            .mapNotNull { entity -> entity.sourceMessageId?.takeIf { it > 0L }?.let { "sms:$it" } }
            .distinct()
    if (smsIds.isEmpty()) return emptyMap()
    return offlinePassbookRepository
        .getSmsByIds(smsIds)
        .associate { record -> record.smsId to record.timestampEpochMillis }
}

internal fun toDeliverySmsCandidates(
    evaluated: List<EvaluatedSmsMessage>,
    blockRuleMatcher: BlockRuleMatcher? = null,
    blockRuleSnapshot: CompiledBlockRuleSnapshot = CompiledBlockRuleSnapshot.EMPTY,
): List<DeliverySmsCandidate> =
    evaluated.mapNotNull { record ->
        if (record.decision.category == SmsCategory.SPAM) return@mapNotNull null
        if (
            blockRuleMatcher != null &&
            blockRuleMatcher.isBlocked(
                snapshot = blockRuleSnapshot,
                senderAddress = record.sms.sender,
                messageBody = record.sms.body,
                isSavedContact = record.sms.isSavedContact,
            )
        ) {
            return@mapNotNull null
        }
        DeliverySmsCandidate(
            smsId = record.sms.messageId,
            sender = record.sms.sender,
            body = record.sms.body,
            timestampEpochMillis = record.sms.timestampEpochMs,
            parsedHeader = record.decision.traiHeader,
            isPhishingFlagged = record.decision.phishingBanner != null,
        )
    }

private fun buildOpenDeliveryReminderCandidates(
    openDeliveryEntities: List<ReminderEntity>,
    deliverySmsTimestampsById: Map<String, Long>,
): List<OpenDeliveryReminderCandidate> =
    openDeliveryEntities.map { entity ->
        val status =
            runCatching { ReminderStatus.valueOf(entity.status) }
                .getOrDefault(ReminderStatus.ACTIVE)
        val deliverySmsTimestamp =
            entity.sourceMessageId
                ?.takeIf { it > 0L }
                ?.let { msgId -> deliverySmsTimestampsById["sms:$msgId"] }
                ?: entity.createdAtEpochMillis
        OpenDeliveryReminderCandidate(
            reminderId = entity.reminderId,
            reminderType = ReminderType.DELIVERY,
            status = status,
            title = entity.title,
            providerName = entity.providerName,
            referenceCode = entity.referenceCode,
            eventEpochMillis = entity.eventEpochMillis,
            deliverySmsTimestampEpochMillis = deliverySmsTimestamp,
            userModifiedAtEpochMillis = entity.userModifiedAtEpochMillis,
        )
    }
