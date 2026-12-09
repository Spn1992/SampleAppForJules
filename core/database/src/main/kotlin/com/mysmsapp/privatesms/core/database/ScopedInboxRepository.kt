package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookEntry
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.extractors.PassbookExtractor
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.UUID

data class EvaluatedSmsMessage(
    val sms: IncomingSms,
    val decision: ClassificationDecision,
    val passbookEntry: PassbookEntry?
)

/**
 * Coordinates deterministic SMS scoring, scoped user Move rules, Passbook ledger gating,
 * and privacy-safe persistence in Room/SQLCipher.
 */
class ScopedInboxRepository(
    private val scopedMoveRuleDao: ScopedMoveRuleDao,
    private val singleMessageOverrideDao: SingleMessageOverrideDao,
    private val classificationAuditDao: ClassificationAuditDao,
    private val passbookDao: PassbookDao,
    val diagnosticLogger: DiagnosticLogger = PrivacySafeLogger(),
    private val scorer: JointSmsScorer = JointSmsScorer(diagnosticLogger = diagnosticLogger),
    private val passbookExtractor: PassbookExtractor = PassbookExtractor(scorer)
) {

    constructor(
        database: PrivateSmsDatabase,
        diagnosticLogger: DiagnosticLogger = PrivacySafeLogger(),
        scorer: JointSmsScorer = JointSmsScorer(diagnosticLogger = diagnosticLogger),
        passbookExtractor: PassbookExtractor = PassbookExtractor(scorer)
    ) : this(
        scopedMoveRuleDao = database.scopedMoveRuleDao(),
        singleMessageOverrideDao = database.singleMessageOverrideDao(),
        classificationAuditDao = database.classificationAuditDao(),
        passbookDao = database.passbookDao(),
        diagnosticLogger = diagnosticLogger,
        scorer = scorer,
        passbookExtractor = passbookExtractor
    )

    @Deprecated("Use PrivateSmsDatabase constructor instead")
    constructor(
        database: SmsAppDatabase,
        diagnosticLogger: DiagnosticLogger = PrivacySafeLogger(),
        scorer: JointSmsScorer = JointSmsScorer(diagnosticLogger = diagnosticLogger),
        passbookExtractor: PassbookExtractor = PassbookExtractor(scorer)
    ) : this(
        scopedMoveRuleDao = database.scopedMoveRuleDao(),
        singleMessageOverrideDao = database.singleMessageOverrideDao(),
        classificationAuditDao = database.classificationAuditDao(),
        passbookDao = database.passbookDao(),
        diagnosticLogger = diagnosticLogger,
        scorer = scorer,
        passbookExtractor = passbookExtractor
    )

    suspend fun evaluateAndPersistBatch(
        messages: List<IncomingSms>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): List<EvaluatedSmsMessage> {
        val rules = scopedMoveRuleDao.getAllRules().map { it.toModel() }
        val overrides = singleMessageOverrideDao
            .getAllOverrides()
            .associate { it.messageId to it.toModel() }

        val decisions = messages.map { sms ->
            sms to scorer.classify(
                sms = sms,
                scopedRules = rules,
                singleMessageOverrides = overrides
            )
        }

        val auditRecords = decisions.map { (_, decision) ->
            ClassificationAuditEntity.fromDecision(decision, nowEpochMs)
        }
        classificationAuditDao.upsertAll(auditRecords)

        val validPassbookByMsgId = passbookExtractor
            .extractBatchDeduplicated(decisions)
            .associateBy { it.sourceMessageId }

        for ((sms, _) in decisions) {
            val pb = validPassbookByMsgId[sms.messageId]
            if (pb != null) {
                passbookDao.insertIgnoreDuplicate(PassbookEntryEntity.fromModel(pb))
            } else {
                // Ensure messages moved out of Transactions or rejected by anchors do not linger in Passbook
                passbookDao.deleteBySourceMessageId(sms.messageId)
            }
        }

        return decisions.map { (sms, decision) ->
            EvaluatedSmsMessage(
                sms = sms,
                decision = decision,
                passbookEntry = validPassbookByMsgId[sms.messageId]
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
    ): ScopedMoveRule? {
        if (scope == RuleScope.JUST_THIS_MESSAGE) {
            singleMessageOverrideDao.upsertOverride(
                SingleMessageOverrideEntity.fromModel(
                    SingleMessageOverride(
                        messageId = anchorSms.messageId,
                        targetCategory = targetCategory,
                        customFolderName = customFolderName,
                        updatedAtEpochMs = nowEpochMs
                    )
                )
            )
            return null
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

        scopedMoveRuleDao.upsertRule(ScopedMoveRuleEntity.fromModel(rule))
        // Clear any single-message override so the scoped rule cleanly governs this message too
        singleMessageOverrideDao.deleteByMessageId(anchorSms.messageId)
        return rule
    }

    suspend fun deleteScopedRule(ruleId: String) {
        scopedMoveRuleDao.deleteRuleById(ruleId)
    }

    suspend fun getAllScopedRules(): List<ScopedMoveRule> =
        scopedMoveRuleDao.getAllRules().map { it.toModel() }

    suspend fun getAllPassbookEntries(): List<PassbookEntry> =
        passbookDao.getAllEntries().map { it.toModel() }

    /**
     * Constraint 3: Every message stays reachable in `All Messages` regardless of category scoring
     * or scoped `Move to` rules; category rules never auto-delete messages.
     */
    fun filterAllMessagesView(evaluated: List<EvaluatedSmsMessage>): List<EvaluatedSmsMessage> =
        evaluated.filter { it.decision.visibleInAllMessages }
}
