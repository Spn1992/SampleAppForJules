package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.extractors.CouponExtractionInput
import com.mysmsapp.privatesms.intelligence.extractors.CouponExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicCouponExtractor
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.extractors.OtpExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

data class EvaluatedSmsMessage(
    val sms: IncomingSms,
    val decision: ClassificationDecision,
    val financialTransaction: FinancialTransaction?,
)

/**
 * Coordinates deterministic SMS scoring, scoped user Move rules, Passbook ledger gating,
 * and privacy-safe persistence in Room/SQLCipher.
 */
@Suppress("LongParameterList", "TooManyFunctions")
class ScopedInboxRepository(
    private val database: PrivateSmsDatabase,
    val diagnosticLogger: DiagnosticLogger = PrivacySafeLogger(),
    private val scorer: JointSmsScorer = JointSmsScorer(diagnosticLogger = diagnosticLogger),
    private val passbookLedgerEngine: PassbookLedgerEngine = PassbookLedgerEngine(scorer = scorer),
    private val passbookRepository: OfflinePassbookRepository = OfflinePassbookRepository(database.passbookDao()),
    private val couponExtractor: CouponExtractorBoundary = DeterministicCouponExtractor(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val blockRuleMatcher: BlockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
    private val scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
    private val otpExtractor: OtpExtractorBoundary = DeterministicOtpExtractor(),
    private val keywordSortingRuleDao: KeywordSortingRuleDao = database.keywordSortingRuleDao(),
) {
    suspend fun evaluateAndPersistBatch(
        messages: List<IncomingSms>,
        nowEpochMs: Long = System.currentTimeMillis(),
        outboundMessageIds: Set<String> = emptySet(),
    ): List<EvaluatedSmsMessage> =
        withContext(ioDispatcher) {
            if (messages.isEmpty()) {
                return@withContext emptyList()
            }
            val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
            val overrides =
                database
                    .singleMessageOverrideDao()
                    .getAllOverrides()
                    .associate { it.messageId to it.toModel() }
            val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }

            val batchDecisions =
                scorer.classifyBatch(
                    messages = messages,
                    scopedRules = rules,
                    singleMessageOverrides = overrides,
                    keywordRules = keywordRules,
                    includeTemplateHash = false,
                )
            val decisions =
                messages.zip(batchDecisions) { sms, decision ->
                    val resolvedDecision =
                        if (sms.messageId in outboundMessageIds) {
                            sanitizeOutboundDecision(decision)
                        } else {
                            enrichDecisionWithLocalEngines(sms, decision)
                        }
                    sms to resolvedDecision
                }

            val auditRecords =
                decisions.map { (_, decision) ->
                    ClassificationAuditEntity.fromDecision(decision, nowEpochMs)
                }
            database.classificationAuditDao().upsertAll(auditRecords)

            val validTxnByMsgId = persistLedgerAndPruneNonTransactions(decisions, nowEpochMs)
            extractAndPersistOffers(decisions, nowEpochMs)

            decisions.map { (sms, decision) ->
                EvaluatedSmsMessage(
                    sms = sms,
                    decision = decision,
                    financialTransaction = validTxnByMsgId[sms.messageId],
                )
            }
        }

    private suspend fun persistLedgerAndPruneNonTransactions(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nowEpochMs: Long,
    ): Map<String, FinancialTransaction> {
        val smsRecords =
            decisions.map { (sms, decision) ->
                PassbookSmsRecord(
                    smsId = sms.messageId,
                    senderAddress = sms.sender,
                    body = sms.body,
                    timestampEpochMillis = sms.timestampEpochMs,
                    simSlot = sms.simSlot,
                    category = decision.category.name,
                )
            }
        val ledgerSummary =
            passbookLedgerEngine.processClassifiedBatch(
                items = decisions,
                referenceTimeEpochMillis = nowEpochMs,
            )
        val validTxnByMsgId = ledgerSummary.allTransactions.associateBy { it.sourceSmsId }
        val linkedSmsIds =
            buildSet {
                for (txn in ledgerSummary.allTransactions) {
                    add(txn.sourceSmsId)
                    txn.pairedSourceSmsId?.let { add(it) }
                }
            }

        passbookRepository.persistComputedLedger(
            messages = smsRecords,
            summary = ledgerSummary,
            nowMillis = nowEpochMs,
        )
        val nonTransactionIds =
            decisions.mapNotNull { (sms, _) ->
                sms.messageId.takeIf { it !in linkedSmsIds }
            }
        if (nonTransactionIds.isNotEmpty()) {
            // Ensure messages moved out of Transactions or rejected by anchors do not linger in Passbook
            // without deleting primary transactions that paired with a secondary SMS ID in an earlier batch.
            passbookRepository.deleteTransactionsByPrimarySourceSmsIds(nonTransactionIds)
        }
        return validTxnByMsgId
    }

    private suspend fun extractAndPersistOffers(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nowEpochMs: Long,
    ) {
        val suppressedIds = passbookRepository.getSuppressedPassbookSmsIds()
        val offerEntities = mutableListOf<ExtractedOfferEntity>()
        val ineligibleIds = mutableListOf<String>()

        for ((sms, decision) in decisions) {
            val isOfferEligible =
                sms.messageId !in suppressedIds &&
                    decision.phishingBanner == null &&
                    (decision.category == SmsCategory.PROMOTIONS || MessageLabel.OFFER in decision.labels)
            if (!isOfferEligible) {
                ineligibleIds += sms.messageId
                continue
            }
            val extracted =
                couponExtractor.extract(
                    CouponExtractionInput(
                        smsId = sms.messageId,
                        sender = sms.sender,
                        body = sms.body,
                        timestampEpochMillis = sms.timestampEpochMs,
                        phishingFlagged = false,
                    ),
                )
            if (extracted != null) {
                offerEntities +=
                    ExtractedOfferEntity.fromExtracted(
                        coupon = extracted,
                        sourceBodyPreview = sms.body,
                        receivedAtEpochMillis = sms.timestampEpochMs,
                        nowEpochMillis = nowEpochMs,
                    )
            } else {
                ineligibleIds += sms.messageId
            }
        }

        if (ineligibleIds.isNotEmpty() || offerEntities.isNotEmpty()) {
            database.extractedOfferDao().syncExtractedOffersBatch(
                ineligibleSourceSmsIds = ineligibleIds,
                newOffers = offerEntities,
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
        nowEpochMs: Long = System.currentTimeMillis(),
    ): ScopedMoveRule? =
        withContext(ioDispatcher) {
            if (scope == RuleScope.JUST_THIS_MESSAGE) {
                database.singleMessageOverrideDao().upsertOverride(
                    SingleMessageOverrideEntity.fromModel(
                        SingleMessageOverride(
                            messageId = anchorSms.messageId,
                            targetCategory = targetCategory,
                            customFolderName = customFolderName,
                            updatedAtEpochMs = nowEpochMs,
                        ),
                    ),
                )
                return@withContext null
            }

            // Compute content-derived template hash and intent labels without existing user overrides
            val baselineDecision = scorer.classify(anchorSms)
            val header = TraiHeaderParser.parse(anchorSms.sender)
            val templateHash = SmsTemplateNormalizer.computeTemplateHash(anchorSms.body)
            val ruleId =
                existingRuleIdToUpdate
                    ?: "rule_${scope.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"

            val rule =
                ScopedMoveRule(
                    ruleId = ruleId,
                    normalizedSender = header.normalizedSender,
                    displaySender = header.rawSender.ifBlank { header.normalizedSender },
                    scope = scope,
                    targetCategory = targetCategory,
                    customFolderName = customFolderName,
                    normalizedTemplateHash = templateHash,
                    intentLabels = baselineDecision.labels,
                    createdAtEpochMs = nowEpochMs,
                    updatedAtEpochMs = nowEpochMs,
                )

            database.scopedMoveRuleDao().upsertRule(ScopedMoveRuleEntity.fromModel(rule))
            // Clear any single-message override so the scoped rule cleanly governs this message too
            database.singleMessageOverrideDao().deleteByMessageId(anchorSms.messageId)
            rule
        }

    suspend fun deleteScopedRule(ruleId: String) =
        withContext(ioDispatcher) {
            database.scopedMoveRuleDao().deleteRuleById(ruleId)
        }

    /**
     * Deletes a custom folder and cleans up all dependent `ScopedMoveRule` and
     * `SingleMessageOverride` rows targeting that folder name so no orphaned rules remain.
     */
    suspend fun deleteCustomFolderAndRules(
        folderId: String,
        folderDisplayName: String,
    ) = withContext(ioDispatcher) {
        val trimmedName = folderDisplayName.trim()
        if (trimmedName.isNotEmpty()) {
            database.scopedMoveRuleDao().deleteRulesByCustomFolderName(trimmedName)
            database.singleMessageOverrideDao().deleteByCustomFolderName(trimmedName)
            keywordSortingRuleDao.deleteByCustomFolderName(trimmedName)
        }
        database.customFolderDao().deleteFolderById(folderId)
    }

    /**
     * Renames a custom folder and updates all dependent `ScopedMoveRule` and
     * `SingleMessageOverride` rows in place.
     */
    suspend fun renameCustomFolderAndRules(
        folder: CustomFolderEntity,
        newDisplayName: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CustomFolderEntity =
        withContext(ioDispatcher) {
            val cleaned = newDisplayName.trim()
            require(cleaned.isNotEmpty()) { "Folder name cannot be blank" }
            val updated =
                folder.copy(
                    displayName = cleaned,
                    normalizedName = cleaned.lowercase(java.util.Locale.US),
                    updatedAtEpochMillis = nowEpochMs,
                )
            database.customFolderDao().upsertFolder(updated)
            if (!folder.displayName.equals(cleaned, ignoreCase = false)) {
                database.scopedMoveRuleDao().renameCustomFolderInRules(
                    oldFolderName = folder.displayName,
                    newFolderName = cleaned,
                    updatedAtEpochMs = nowEpochMs,
                )
                database.singleMessageOverrideDao().renameCustomFolderInOverrides(
                    oldFolderName = folder.displayName,
                    newFolderName = cleaned,
                    updatedAtEpochMs = nowEpochMs,
                )
                keywordSortingRuleDao.renameCustomFolder(
                    oldFolderName = folder.displayName,
                    newFolderName = cleaned,
                    updatedAtEpochMs = nowEpochMs,
                )
            }
            updated
        }

    /**
     * Evaluates whether a message matches any persisted `SENDER`, `HEADER`, `PREFIX`, or `KEYWORD`
     * block rule in `block_rules` without mutating or deleting `TelephonyProvider` rows.
     */
    suspend fun isMessageBlocked(
        senderAddress: String?,
        messageBody: String? = null,
    ): Boolean =
        withContext(ioDispatcher) {
            blockRuleMatcher.isBlocked(
                senderAddress = senderAddress,
                messageBody = messageBody,
            )
        }

    suspend fun evaluateBatchWithPersistedRules(
        messages: List<IncomingSms>,
        outboundMessageIds: Set<String> = emptySet(),
    ): Map<String, ClassificationDecision> =
        withContext(ioDispatcher) {
            if (messages.isEmpty()) return@withContext emptyMap()
            val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
            val overrides =
                database
                    .singleMessageOverrideDao()
                    .getAllOverrides()
                    .associate { it.messageId to it.toModel() }
            val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }
            val batchDecisions =
                scorer.classifyBatch(
                    messages = messages,
                    scopedRules = rules,
                    singleMessageOverrides = overrides,
                    keywordRules = keywordRules,
                    includeTemplateHash = false,
                )
            val enrichedAuditDecisions = ArrayList<ClassificationDecision>()
            val scamFlaggedIds = ArrayList<String>()
            val result =
                buildMap(messages.size) {
                    for (i in messages.indices) {
                        val sms = messages[i]
                        val base = batchDecisions[i]
                        val enriched =
                            if (sms.messageId in outboundMessageIds) {
                                sanitizeOutboundDecision(base)
                            } else {
                                enrichDecisionWithLocalEngines(sms, base)
                            }
                        put(sms.messageId, enriched)
                        if (enriched !== base) {
                            enrichedAuditDecisions += enriched
                            if (enriched.phishingBanner != null) {
                                scamFlaggedIds += sms.messageId
                            }
                        }
                    }
                }
            persistEnrichedEvaluationArtifacts(
                enrichedDecisions = enrichedAuditDecisions,
                scamFlaggedIds = scamFlaggedIds,
                nowEpochMs = System.currentTimeMillis(),
            )
            result
        }

    private suspend fun persistEnrichedEvaluationArtifacts(
        enrichedDecisions: List<ClassificationDecision>,
        scamFlaggedIds: List<String>,
        nowEpochMs: Long,
    ) {
        if (enrichedDecisions.isNotEmpty()) {
            database.classificationAuditDao().upsertAll(
                enrichedDecisions.map { decision ->
                    ClassificationAuditEntity.fromDecision(
                        decision = decision,
                        evaluatedAtEpochMs = nowEpochMs,
                    )
                },
            )
        }
        if (scamFlaggedIds.isNotEmpty()) {
            database.extractedOfferDao().syncExtractedOffersBatch(
                ineligibleSourceSmsIds = scamFlaggedIds,
                newOffers = emptyList(),
            )
            passbookRepository.deleteTransactionsBySourceSmsIds(scamFlaggedIds)
        }
    }

    private fun sanitizeOutboundDecision(decision: ClassificationDecision): ClassificationDecision {
        val hasPhishing = decision.phishingBanner != null
        val hasOtp = MessageLabel.OTP in decision.labels
        return if (!hasPhishing && !hasOtp) {
            decision
        } else {
            decision.copy(
                phishingBanner = null,
                labels = decision.labels - MessageLabel.OTP,
            )
        }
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
                                        ?: SCAM_FALLBACK_RULE_ID,
                                title = SCAM_BANNER_TITLE,
                                description =
                                    scamResult.summaryReason
                                        ?: SCAM_BANNER_FALLBACK_DESCRIPTION,
                            ),
                        passbookEligible = false,
                        whyIsThisHere =
                            updated.whyIsThisHere.copy(
                                passbookNote = PASSBOOK_BLOCKED_PHISHING_NOTE,
                            ),
                    )
            }
        } else if (updated.passbookEligible) {
            updated =
                updated.copy(
                    passbookEligible = false,
                    whyIsThisHere =
                        updated.whyIsThisHere.copy(
                            passbookNote = PASSBOOK_BLOCKED_PHISHING_NOTE,
                        ),
                )
        }
        if (updated.phishingBanner == null && MessageLabel.OTP !in updated.labels && otpExtractor.extract(sms.body) != null) {
            updated = updated.copy(labels = updated.labels + MessageLabel.OTP)
        }
        return updated
    }

    suspend fun getRulesRevisionToken(): String =
        withContext(ioDispatcher) {
            val ruleCount = database.scopedMoveRuleDao().countAll()
            val maxRuleUpdated = database.scopedMoveRuleDao().getMaxUpdatedAt()
            val overrideCount = database.singleMessageOverrideDao().countAll()
            val maxOverrideUpdated = database.singleMessageOverrideDao().getMaxUpdatedAt()
            val keywordRuleCount = keywordSortingRuleDao.countAll()
            val maxKeywordRuleUpdated = keywordSortingRuleDao.getMaxUpdatedAt()
            "$ruleCount:$maxRuleUpdated:$overrideCount:$maxOverrideUpdated:$keywordRuleCount:$maxKeywordRuleUpdated"
        }

    suspend fun getAllScopedRules(): List<ScopedMoveRule> =
        withContext(ioDispatcher) {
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

    companion object {
        private const val SCAM_FALLBACK_RULE_ID = "SCAM_HEURISTIC_V1"
        private const val SCAM_BANNER_TITLE = "Potential scam or phishing SMS"
        private const val SCAM_BANNER_FALLBACK_DESCRIPTION =
            "Suspicious message detected. Verify sender before clicking links."
        private const val PASSBOOK_BLOCKED_PHISHING_NOTE =
            "Blocked from Passbook (phishing guard)"
    }
}
