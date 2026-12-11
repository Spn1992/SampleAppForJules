package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.TelephonySmsBatchIngestor
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges batched Android Telephony SMS/MMS ingestion into the encrypted SQLCipher stores:
 * 1. Scores each batch with [ScopedInboxRepository] (running `JointSmsScorer` with persisted
 *    `ScopedMoveRule` and `SingleMessageOverride` rows).
 * 2. Persists message metadata rows into [OfflinePassbookRepository] (`sms_message_meta`).
 * 3. Reconciles externally deleted Telephony IDs in chunks.
 * 4. On sync completion, recomputes the live multi-state Passbook ledger and AutoPay reminders
 *    using [PassbookLedgerEngine] ONLY when financial messages changed, querying only financial
 *    messages instead of loading the entire corpus into memory.
 */
@Singleton
class SqlCipherTelephonySmsBatchIngestor(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val ledgerEngine: PassbookLedgerEngine = PassbookLedgerEngine(),
) : TelephonySmsBatchIngestor {
    @Inject
    constructor(
        scopedInboxRepository: ScopedInboxRepository,
        offlinePassbookRepository: OfflinePassbookRepository,
    ) : this(
        scopedInboxRepository = scopedInboxRepository,
        offlinePassbookRepository = offlinePassbookRepository,
        ledgerEngine = PassbookLedgerEngine(),
    )

    private val passbookDirty = AtomicBoolean(false)

    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
        if (messages.isEmpty()) return emptyMap()
        val nowMs = System.currentTimeMillis()
        val incoming =
            messages.map { msg ->
                IncomingSms(
                    messageId = msg.smsId,
                    sender = msg.senderAddress,
                    body = msg.body,
                    timestampEpochMs = msg.timestampEpochMs,
                    formattedTime = msg.formattedTime,
                )
            }
        val evaluated =
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = incoming,
                nowEpochMs = nowMs,
            )
        val decisionById = evaluated.associate { it.sms.messageId to it.decision }

        var batchHasFinancial = false
        val records =
            messages.map { msg ->
                val decision = decisionById[msg.smsId]
                val isFinancial = decision != null && isFinancialDecision(decision)
                if (isFinancial) {
                    batchHasFinancial = true
                }
                val categoryName =
                    if (isFinancial) {
                        SmsCategory.TRANSACTIONS.name
                    } else {
                        decision?.category?.name ?: SmsCategory.GENERAL.name
                    }
                PassbookSmsRecord(
                    smsId = msg.smsId,
                    senderAddress = msg.senderAddress,
                    body = msg.body,
                    timestampEpochMillis = msg.timestampEpochMs,
                    simSlot = msg.simSlot,
                    category = categoryName,
                )
            }
        offlinePassbookRepository.upsertSmsMessages(records, nowMillis = nowMs)
        if (batchHasFinancial) {
            passbookDirty.set(true)
        }
        return decisionById
    }

    override suspend fun reconcileDeletedTelephonyIds(
        pageSize: Int,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): Int {
        val result =
            offlinePassbookRepository.pruneMissingTelephonyIds(
                pageSize = pageSize,
                financialCategory = SmsCategory.TRANSACTIONS.name,
                findPresentIds = findPresentIds,
            )
        if (result.prunedFinancialCount > 0) {
            passbookDirty.set(true)
        }
        return result.prunedMessageCount
    }

    override suspend fun finalizePassbookSnapshot() {
        if (!passbookDirty.compareAndSet(true, false)) {
            return
        }
        val financialMessages =
            offlinePassbookRepository.getFinancialMessagesSnapshot(
                financialCategory = SmsCategory.TRANSACTIONS.name,
            )
        val overrides = offlinePassbookRepository.getUserOverridesSnapshot()
        val nowMs = System.currentTimeMillis()
        val referenceTime = financialMessages.maxOfOrNull { it.timestampEpochMillis } ?: nowMs
        val summary =
            ledgerEngine.processCorpus(
                messages = financialMessages,
                userOverrides = overrides,
                referenceTimeEpochMillis = referenceTime,
            )
        offlinePassbookRepository.persistComputedLedger(
            messages = emptyList(),
            summary = summary,
            nowMillis = nowMs,
            clearExistingDerived = true,
        )
    }

    private fun isFinancialDecision(decision: ClassificationDecision): Boolean {
        if (decision.category == SmsCategory.TRANSACTIONS) return true
        return decision.labels.any { it in FINANCIAL_LABELS }
    }

    companion object {
        private val FINANCIAL_LABELS =
            setOf(
                MessageLabel.BANKING,
                MessageLabel.FINANCIAL_TRANSACTION,
                MessageLabel.DEBIT,
                MessageLabel.CREDIT,
                MessageLabel.REFUND,
                MessageLabel.BALANCE_UPDATE,
                MessageLabel.BILL,
                MessageLabel.MANDATE,
                MessageLabel.LOAN,
            )
    }
}
