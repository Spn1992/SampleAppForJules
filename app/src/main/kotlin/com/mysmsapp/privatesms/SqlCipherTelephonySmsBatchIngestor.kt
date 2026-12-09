package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsMessage
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.TelephonySmsBatchIngestor
import com.mysmsapp.privatesms.intelligence.extractors.PassbookIngestionPort
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges batched Android Telephony SMS/MMS ingestion into the encrypted SQLCipher stores:
 * 1. Scores each batch with [ScopedInboxRepository] (running `JointSmsScorer` with persisted
 *    `ScopedMoveRule` and `SingleMessageOverride` rows).
 * 2. Persists message metadata rows into [OfflinePassbookRepository] (`sms_message_meta`).
 * 3. On sync completion, recomputes the live multi-state Passbook ledger and AutoPay reminders
 *    using [PassbookLedgerEngine] and persists the snapshot to SQLCipher.
 */
@Singleton
class SqlCipherTelephonySmsBatchIngestor @Inject constructor(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val passbookIngestionPort: PassbookIngestionPort,
) : TelephonySmsBatchIngestor {

    override suspend fun ingestBatch(
        messages: List<IngestedTelephonyMessage>,
    ): Map<String, ClassificationDecision> {
        if (messages.isEmpty()) return emptyMap()
        val nowMs = System.currentTimeMillis()
        val incoming = messages.map { msg ->
            IncomingSms(
                messageId = msg.smsId,
                sender = msg.senderAddress,
                body = msg.body,
                timestampEpochMs = msg.timestampEpochMs,
                formattedTime = msg.formattedTime,
            )
        }
        val evaluated = scopedInboxRepository.evaluateAndPersistBatch(
            messages = incoming,
            nowEpochMs = nowMs,
        )
        val decisionById = evaluated.associate { it.sms.messageId to it.decision }

        val records = messages.map { msg ->
            val categoryName = decisionById[msg.smsId]?.category?.name ?: "GENERAL"
            PassbookSmsMessage(
                smsId = msg.smsId,
                senderAddress = msg.senderAddress,
                body = msg.body,
                timestampEpochMillis = msg.timestampEpochMs,
                simSlot = msg.simSlot,
                category = categoryName,
            )
        }
        offlinePassbookRepository.upsertSmsMessages(records, nowMillis = nowMs)
        return decisionById
    }

    override suspend fun finalizePassbookSnapshot() {
        val allMessages = offlinePassbookRepository.getAllMessagesSnapshot()
        val overrides = offlinePassbookRepository.getUserOverridesSnapshot()
        val nowMs = System.currentTimeMillis()
        val referenceTime = allMessages.maxOfOrNull { it.timestampEpochMillis } ?: nowMs
        val summary = passbookIngestionPort.processCorpus(
            messages = allMessages,
            userOverrides = overrides,
            referenceTimeEpochMillis = referenceTime,
        )
        offlinePassbookRepository.persistComputedLedger(
            messages = allMessages,
            summary = summary,
            nowMillis = nowMs,
        )
    }
}
