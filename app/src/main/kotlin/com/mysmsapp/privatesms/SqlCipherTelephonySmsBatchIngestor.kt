package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.TelephonySmsBatchIngestor
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicSmartCardExtractor
import com.mysmsapp.privatesms.intelligence.extractors.ExtractionConfidence
import com.mysmsapp.privatesms.intelligence.extractors.OtpExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardInput
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges batched Android Telephony SMS/MMS ingestion into the encrypted SQLCipher stores:
 * 1. Scores each batch with [ScopedInboxRepository] (running `JointSmsScorer` with persisted
 *    `ScopedMoveRule` and `SingleMessageOverride` rows) and upserts `sms_message_meta` once.
 * 2. Runs on-device [SmartCardExtractorBoundary] on non-promotional (`-T`, `-S`, `-G`) SMS to
 *    persist active or suggested bill/travel reminders via [DirectBootScheduleCoordinator].
 * 3. Reconciles externally deleted Telephony IDs in chunks.
 * 4. On sync completion, recomputes the live multi-state Passbook ledger and AutoPay reminders
 *    using [PassbookLedgerEngine] ONLY when financial messages changed, querying only
 *    financial-eligible rows (`passbookEligible = 1 AND phishingFlagged = 0`) with
 *    `alreadyGated = true` and persisting only derived ledger tables.
 */
@Singleton
@Suppress("LongParameterList")
class SqlCipherTelephonySmsBatchIngestor(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val ledgerEngine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val smartCardExtractor: SmartCardExtractorBoundary = DeterministicSmartCardExtractor(),
    private val scheduleCoordinator: DirectBootScheduleCoordinator? = null,
    private val capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    private val scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
    private val otpExtractor: OtpExtractorBoundary = DeterministicOtpExtractor(),
    private val pruneReconcileIntervalMs: Long = DEFAULT_PRUNE_RECONCILE_INTERVAL_MS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) : TelephonySmsBatchIngestor {
    @Inject
    constructor(
        scopedInboxRepository: ScopedInboxRepository,
        offlinePassbookRepository: OfflinePassbookRepository,
        scheduleCoordinator: DirectBootScheduleCoordinator,
    ) : this(
        scopedInboxRepository = scopedInboxRepository,
        offlinePassbookRepository = offlinePassbookRepository,
        ledgerEngine = PassbookLedgerEngine(),
        smartCardExtractor = DeterministicSmartCardExtractor(),
        scheduleCoordinator = scheduleCoordinator,
        capabilities = IntelligenceCapabilityFlags.ReleaseDefault,
        scamDetector = DeterministicScamDetector(),
        otpExtractor = DeterministicOtpExtractor(),
        pruneReconcileIntervalMs = DEFAULT_PRUNE_RECONCILE_INTERVAL_MS,
        clockMillis = { System.currentTimeMillis() },
    )

    private val passbookDirty = AtomicBoolean(false)
    private val pruneInFlight = AtomicBoolean(false)
    private val lastPruneReconcileEpochMs = AtomicLong(Long.MIN_VALUE)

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
        val enrichedEvaluated =
            evaluated.map { record ->
                val enrichedDecision = enrichDecisionWithLocalEngines(record.sms, record.decision)
                if (enrichedDecision === record.decision) {
                    record
                } else {
                    record.copy(decision = enrichedDecision)
                }
            }
        val decisionById = enrichedEvaluated.associate { it.sms.messageId to it.decision }
        if (enrichedEvaluated.any { isFinancialDecision(it.decision) }) {
            passbookDirty.set(true)
        }
        extractSmartCards(enrichedEvaluated, nowMs)
        return decisionById
    }

    private fun enrichDecisionWithLocalEngines(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): ClassificationDecision {
        var updated = decision
        if (updated.phishingBanner == null) {
            val scamResult =
                scamDetector.evaluate(
                    ScamEvaluationInput(
                        sender = sms.sender,
                        body = sms.body,
                    ),
                )
            if (scamResult.isSuspicious) {
                updated =
                    updated.copy(
                        phishingBanner =
                            PhishingBanner(
                                ruleId =
                                    scamResult.signals
                                        .firstOrNull()
                                        ?.type
                                        ?.name
                                        ?: "SCAM_HEURISTIC_V1",
                                title = "Potential scam or phishing SMS",
                                description =
                                    scamResult.summaryReason
                                        ?: "Suspicious message detected. Verify sender before clicking links.",
                            ),
                        passbookEligible = false,
                    )
            }
        }
        if (MessageLabel.OTP !in updated.labels && otpExtractor.extract(sms.body) != null) {
            updated = updated.copy(labels = updated.labels + MessageLabel.OTP)
        }
        return updated
    }

    private suspend fun extractSmartCards(
        evaluated: List<com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage>,
        nowMs: Long,
    ) {
        val coordinator = scheduleCoordinator ?: return
        if (!capabilities.nonAutoPayTravelAndBillRemindersEnabled) return

        for (record in evaluated) {
            if (record.decision.phishingBanner != null) continue
            val header = TraiHeaderParser.parse(record.sms.sender)
            if (header.suffix == TraiSuffix.P) continue

            val extracted =
                smartCardExtractor.extract(
                    input =
                        SmartCardInput(
                            smsId = record.sms.messageId,
                            sender = record.sms.sender,
                            body = record.sms.body,
                            timestampEpochMillis = record.sms.timestampEpochMs,
                        ),
                    nowEpochMillis = nowMs,
                ) ?: continue

            val reminderId =
                UUID
                    .nameUUIDFromBytes(
                        "privatesms:smart-card:${extracted.sourceSmsId}:${extracted.category.name}".toByteArray(),
                    ).toString()
            val status =
                when (extracted.confidence) {
                    ExtractionConfidence.HIGH -> ReminderStatus.ACTIVE
                    ExtractionConfidence.MEDIUM -> ReminderStatus.SUGGESTED
                }
            runCatching {
                coordinator.scheduleExtractedReminder(
                    reminderId = reminderId,
                    sourceMessageId = extracted.sourceMessageNumericId,
                    reminderType = extracted.reminderType,
                    title = extracted.title,
                    providerName = extracted.providerName,
                    eventEpochMillis = extracted.eventEpochMillis,
                    triggerEpochMillisList = extracted.alertTriggerEpochMillis,
                    amountPaise = extracted.amountPaise,
                    referenceCode = extracted.referenceCode,
                    status = status,
                    nowEpochMillis = nowMs,
                )
            }
        }
    }

    override suspend fun reconcileDeletedTelephonyIds(
        pageSize: Int,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): Int {
        val nowMs = clockMillis()
        val lastRunMs = lastPruneReconcileEpochMs.get()
        if (
            pruneReconcileIntervalMs > 0L &&
            lastRunMs != Long.MIN_VALUE &&
            nowMs - lastRunMs in 0L until pruneReconcileIntervalMs
        ) {
            return 0
        }
        if (!pruneInFlight.compareAndSet(false, true)) {
            return 0
        }
        return try {
            var probeFailed = false
            val result =
                offlinePassbookRepository.pruneMissingTelephonyIds(
                    pageSize = pageSize,
                    financialCategory = SmsCategory.TRANSACTIONS.name,
                    findPresentIds = { chunk ->
                        findPresentIds(chunk).also { present ->
                            if (present == null) {
                                probeFailed = true
                            }
                        }
                    },
                )
            if (!probeFailed) {
                lastPruneReconcileEpochMs.set(clockMillis())
            }
            if (result.prunedFinancialCount > 0) {
                passbookDirty.set(true)
            }
            result.prunedMessageCount
        } finally {
            pruneInFlight.set(false)
        }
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
            pruneHiddenSuppressed = false,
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
        const val DEFAULT_PRUNE_RECONCILE_INTERVAL_MS: Long = 5L * 60L * 1000L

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
