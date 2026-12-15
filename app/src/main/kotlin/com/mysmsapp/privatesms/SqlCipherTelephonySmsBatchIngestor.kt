package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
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
 *    `ScopedMoveRule` and `SingleMessageOverride` rows) and upserts `sms_message_meta` once.
 * 2. Reconciles externally deleted Telephony IDs in chunks.
 * 3. On sync completion, recomputes the live multi-state Passbook ledger and AutoPay reminders
 *    using [PassbookLedgerEngine] ONLY when financial messages changed, querying only
 *    financial-eligible rows (`passbookEligible = 1 AND phishingFlagged = 0`) with
 *    `alreadyGated = true` and persisting only derived ledger tables.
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
        val suppressedIds = offlinePassbookRepository.getSuppressedPassbookSmsIds()
        val visibleMessages =
            if (suppressedIds.isEmpty()) {
                messages
            } else {
                messages.filter { it.smsId !in suppressedIds }
            }
        if (visibleMessages.isEmpty()) return emptyMap()
        val nowMs = System.currentTimeMillis()
        val incoming =
            visibleMessages.map { msg ->
                IncomingSms(
                    messageId = msg.smsId,
                    sender = msg.senderAddress,
                    body = msg.body,
                    timestampEpochMs = msg.timestampEpochMs,
                    formattedTime = msg.formattedTime,
                    simSlot = msg.simSlot,
                )
            }
        val evaluated =
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = incoming,
                nowEpochMs = nowMs,
            )
        val decisionById = evaluated.associate { it.sms.messageId to it.decision }
        if (evaluated.any { isFinancialDecision(it.decision) }) {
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
        val prunedHidden = offlinePassbookRepository.pruneHiddenSuppressedMessages()
        if (prunedHidden > 0) {
            passbookDirty.set(true)
        }
        if (!passbookDirty.compareAndSet(true, false)) {
            return
        }
        val financialMessages = offlinePassbookRepository.getFinancialEligibleMessagesSnapshot()
        val overrides = offlinePassbookRepository.getUserOverridesSnapshot()
        val nowMs = System.currentTimeMillis()
        val referenceTime = financialMessages.maxOfOrNull { it.timestampEpochMillis } ?: nowMs
        val summary =
            ledgerEngine.processCorpus(
                messages = financialMessages,
                userOverrides = overrides,
                referenceTimeEpochMillis = referenceTime,
                alreadyGated = true,
            )
        offlinePassbookRepository.persistDerivedLedgerOnly(
            summary = summary,
            nowMillis = nowMs,
            clearExistingDerived = true,
        )
    }

    override suspend fun evaluateBatchWithPersistedRules(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
        if (messages.isEmpty()) return emptyMap()
        val incoming =
            messages.map { msg ->
                IncomingSms(
                    messageId = msg.smsId,
                    sender = msg.senderAddress,
                    body = msg.body,
                    timestampEpochMs = msg.timestampEpochMs,
                    formattedTime = msg.formattedTime,
                    simSlot = msg.simSlot,
                )
            }
        return scopedInboxRepository.evaluateBatchWithPersistedRules(incoming)
    }

    override suspend fun getRulesRevisionToken(): String = scopedInboxRepository.getRulesRevisionToken()

    private fun isFinancialDecision(decision: ClassificationDecision): Boolean {
        if (decision.passbookEligible && decision.phishingBanner == null) return true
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
