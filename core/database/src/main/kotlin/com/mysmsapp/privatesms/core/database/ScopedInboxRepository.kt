package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalDetector
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class EvaluatedSmsMessage(
    val sms: IncomingSms,
    val decision: ClassificationDecision,
    val financialTransaction: FinancialTransaction?,
    val extractedUrls: List<String> = emptyList(),
    val isUnknownSender: Boolean = false
)

/**
 * Coordinates deterministic SMS scoring, scoped user Move rules, Passbook ledger gating,
 * scam/phishing detection, and privacy-safe persistence in Room/SQLCipher.
 */
class ScopedInboxRepository(
    private val database: PrivateSmsDatabase,
    val diagnosticLogger: DiagnosticLogger = PrivacySafeLogger(),
    private val scorer: JointSmsScorer = JointSmsScorer(diagnosticLogger = diagnosticLogger),
    private val passbookLedgerEngine: PassbookLedgerEngine = PassbookLedgerEngine(scorer = scorer),
    private val passbookRepository: OfflinePassbookRepository = OfflinePassbookRepository(database.passbookDao()),
    private val scamDetector: ScamSignalDetector = ScamSignalDetector(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    suspend fun evaluateAndPersistBatch(
        messages: List<IncomingSms>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): List<EvaluatedSmsMessage> = withContext(ioDispatcher) {
        val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
        val overrides = database.singleMessageOverrideDao()
            .getAllOverrides()
            .associate { it.messageId to it.toModel() }

        val evaluatedRaw = messages.map { sms ->
            val baseDecision = scorer.classify(
                sms = sms,
                scopedRules = rules,
                singleMessageOverrides = overrides
            )
            val scamAssessment = scamDetector.analyze(sms)
            val effectiveDecision = if (baseDecision.phishingBanner == null && scamAssessment.isSuspicious) {
                baseDecision.copy(
                    phishingBanner = scamAssessment.toPhishingBanner(),
                    passbookEligible = false,
                )
            } else {
                baseDecision
            }
            Triple(sms, effectiveDecision, scamAssessment)
        }

        val decisions = evaluatedRaw.map { it.first to it.second }

        val auditRecords = decisions.map { (_, decision) ->
            ClassificationAuditEntity.fromDecision(decision, nowEpochMs)
        }
        database.classificationAuditDao().upsertAll(auditRecords)

        val smsRecords = decisions.map { (sms, decision) ->
            PassbookSmsRecord(
                smsId = sms.messageId,
                senderAddress = sms.sender,
                body = sms.body,
                timestampEpochMillis = sms.timestampEpochMs,
                category = decision.category.displayName
            )
        }
        val ledgerSummary = passbookLedgerEngine.processClassifiedBatch(
            items = decisions,
            referenceTimeEpochMillis = nowEpochMs
        )
        val validTxnByMsgId = ledgerSummary.allTransactions.associateBy { it.sourceSmsId }

        passbookRepository.persistComputedLedger(
            messages = smsRecords,
            summary = ledgerSummary,
            nowMillis = nowEpochMs
        )
        for ((sms, _) in decisions) {
            if (validTxnByMsgId[sms.messageId] == null) {
                // Ensure messages moved out of Transactions or rejected by anchors do not linger in Passbook
                passbookRepository.deleteTransactionsBySourceSmsId(sms.messageId)
            }
        }

        evaluatedRaw.map { (sms, decision, scam) ->
            EvaluatedSmsMessage(
                sms = sms,
                decision = decision,
                financialTransaction = validTxnByMsgId[sms.messageId],
                extractedUrls = scam.extractedUrls,
                isUnknownSender = scam.isUnknownSender
            )
        }
    }

    /**
     * Applies a user Move decision:
     * - `SIMILAR_MESSAGES`: saves a template+intent scoped rule for `<Sender>`
     * - `ALL_NON_OTP`: saves a sender rule protected by the non-overridable transactional safety guard
     * - `JUST_THIS_MESSAGE`: moves only this single `messageId` without creating a future rule
     */
    suspend fun applyMoveDecision(
        anchorSms: IncomingSms,
        targetCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String? = null,
        existingRuleIdToUpdate: String? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ): ScopedMoveRule? = withContext(ioDispatcher) {
        if (scope == RuleScope.JUST_THIS_MESSAGE) {
            database.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity.fromModel(
                    SingleMessageOverride(
                        messageId = anchorSms.messageId,
                        targetCategory = targetCategory,
                        customFolderName = customFolderName,
                        updatedAtEpochMs = nowEpochMs
                    )
                )
            )
            return@withContext null
        }

        // Compute content-derived template hash and intent labels without existing user overrides
        val baselineDecision = scorer.classify(anchorSms)
        val header = TraiHeaderParser.parse(anchorSms.sender)
        val templateHash = SmsTemplateNormalizer.computeTemplateHash(anchorSms.body)
        val ruleId = existingRuleIdToUpdate
            ?: "rule_${scope.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"

        val rule = ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = header.normalizedSender,
            displaySender = header.rawSender.ifBlank { header.normalizedSender },
            scope = scope,
            targetCategory = targetCategory,
            customFolderName = customFolderName,
            normalizedTemplateHash = templateHash,
            intentLabels = baselineDecision.labels,
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs
        )

        database.scopedMoveRuleDao().upsertRule(ScopedMoveRuleEntity.fromModel(rule))
        // Clear any single-message override so the scoped rule cleanly governs this message too
        database.singleMessageOverrideDao().deleteByMessageId(anchorSms.messageId)
        rule
    }

    suspend fun deleteScopedRule(ruleId: String) = withContext(ioDispatcher) {
        database.scopedMoveRuleDao().deleteRuleById(ruleId)
    }

    suspend fun getAllScopedRules(): List<ScopedMoveRule> = withContext(ioDispatcher) {
        database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
    }

    suspend fun getAllPassbookTransactions(): List<com.mysmsapp.privatesms.core.model.FinancialTransaction> =
        withContext(ioDispatcher) {
            database.passbookDao().getTransactionsSnapshot().map { it.toDomain() }
        }

    /**
     * Constraint 3: Every message stays reachable in `All Messages` regardless of category scoring
     * or scoped `Move to` rules; category rules never auto-delete messages.
     */
    fun filterAllMessagesView(evaluated: List<EvaluatedSmsMessage>): List<EvaluatedSmsMessage> =
        evaluated.filter { it.decision.visibleInAllMessages }
}
