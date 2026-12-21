package com.mysmsapp.privatesms.core.database

import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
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
    private val scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
    private val otpExtractor: OtpExtractorBoundary = DeterministicOtpExtractor(),
    private val keywordSortingRuleDao: KeywordSortingRuleDao = database.keywordSortingRuleDao(),
    private val enrichmentPipeline: MessageEnrichmentPipeline =
        MessageEnrichmentPipeline(
            classificationAuditDao = database.classificationAuditDao(),
            extractedOfferDao = database.extractedOfferDao(),
            passbookRepository = passbookRepository,
            scamDetector = scamDetector,
            otpExtractor = otpExtractor,
        ),
) {
    @Suppress("LongParameterList")
    suspend fun evaluateAndPersistBatch(
        messages: List<IncomingSms>,
        nowEpochMs: Long = System.currentTimeMillis(),
        outboundMessageIds: Set<String> = emptySet(),
        persistDerivedLedger: Boolean = false,
        suppressedSmsIds: Set<String>? = null,
        pruneHiddenSuppressed: Boolean = true,
        extractInMemoryTransactions: Boolean = false,
    ): List<EvaluatedSmsMessage> =
        withContext(ioDispatcher) {
            if (messages.isEmpty()) {
                return@withContext emptyList()
            }
            val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
            val overrides = loadOverridesForMessages(messages)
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
                            enrichmentPipeline.sanitizeOutboundDecision(decision)
                        } else {
                            enrichmentPipeline.enrichDecision(sms, decision)
                        }
                    sms to resolvedDecision
                }

            val auditRecords =
                decisions.map { (_, decision) ->
                    ClassificationAuditEntity.fromDecision(decision, nowEpochMs)
                }
            database.classificationAuditDao().upsertAll(auditRecords)

            val resolvedSuppressedIds =
                when {
                    suppressedSmsIds != null -> suppressedSmsIds
                    !pruneHiddenSuppressed || !persistDerivedLedger ->
                        passbookRepository.getSuppressedPassbookSmsIds()
                    else -> null
                }

            val validTxnByMsgId =
                persistLedgerAndPruneNonTransactions(
                    decisions = decisions,
                    nowEpochMs = nowEpochMs,
                    persistDerivedLedger = persistDerivedLedger,
                    suppressedSmsIds = resolvedSuppressedIds,
                    pruneHiddenSuppressed = pruneHiddenSuppressed,
                    extractInMemoryTransactions = extractInMemoryTransactions,
                )
            extractAndPersistOffers(
                decisions = decisions,
                nowEpochMs = nowEpochMs,
                suppressedSmsIds = resolvedSuppressedIds,
            )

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
        persistDerivedLedger: Boolean,
        suppressedSmsIds: Set<String>?,
        pruneHiddenSuppressed: Boolean,
        extractInMemoryTransactions: Boolean = false,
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
        if (!persistDerivedLedger) {
            return persistMetadataAndPruneWithoutDerivedLedger(
                decisions = decisions,
                smsRecords = smsRecords,
                nowEpochMs = nowEpochMs,
                suppressedSmsIds = suppressedSmsIds,
                extractInMemoryTransactions = extractInMemoryTransactions,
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
            suppressedSmsIds = suppressedSmsIds,
            pruneHiddenSuppressed = pruneHiddenSuppressed,
        )
        val nonTransactionIds =
            decisions.mapNotNull { (sms, _) ->
                sms.messageId.takeIf { it !in linkedSmsIds }
            }
        if (nonTransactionIds.isNotEmpty()) {
            // Ensure messages moved out of Transactions or rejected by anchors do not linger in Passbook
            // (pruning primary transactions, linked reminders, and orphaned/stale accounts)
            // without deleting primary transactions that paired with a secondary SMS ID in an earlier batch.
            val affectedAccountIds =
                passbookRepository.pruneNonTransactionDerivedRowsByPrimarySourceSmsIds(nonTransactionIds)
            if (affectedAccountIds.isNotEmpty()) {
                recomputeSurvivingAccountsAfterPrune(affectedAccountIds, nowEpochMs)
            }
        }
        return validTxnByMsgId
    }

    private suspend fun persistMetadataAndPruneWithoutDerivedLedger(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        smsRecords: List<PassbookSmsRecord>,
        nowEpochMs: Long,
        suppressedSmsIds: Set<String>?,
        extractInMemoryTransactions: Boolean,
    ): Map<String, FinancialTransaction> {
        val suppressedIds = suppressedSmsIds ?: passbookRepository.getSuppressedPassbookSmsIds()
        val visibleSmsRecords =
            if (suppressedIds.isEmpty()) {
                smsRecords
            } else {
                smsRecords.filter { it.smsId !in suppressedIds }
            }
        passbookRepository.upsertSmsMessages(
            messages = visibleSmsRecords,
            nowMillis = nowEpochMs,
        )
        if (!extractInMemoryTransactions) {
            return emptyMap()
        }
        return passbookLedgerEngine
            .processClassifiedBatch(
                items = decisions,
                referenceTimeEpochMillis = nowEpochMs,
            ).allTransactions
            .associateBy { it.sourceSmsId }
    }

    private suspend fun recomputeSurvivingAccountsAfterPrune(
        affectedAccountIds: List<String>,
        nowEpochMs: Long,
    ) {
        val remainingTransactions = passbookRepository.getTransactionsByAccountIds(affectedAccountIds)
        if (remainingTransactions.isEmpty()) return
        val recomputedAccounts =
            passbookLedgerEngine
                .buildSummaryFromPersistedRows(
                    transactions = remainingTransactions,
                    referenceTimeEpochMillis = nowEpochMs,
                ).accounts
        if (recomputedAccounts.isNotEmpty()) {
            passbookRepository.persistDerivedLedgerDelta(
                accounts = recomputedAccounts,
                nowMillis = nowEpochMs,
                pruneHiddenSuppressed = false,
            )
        }
    }

    internal suspend fun extractAndPersistOffers(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nowEpochMs: Long,
        suppressedSmsIds: Set<String>? = null,
    ) {
        val offerEntities = mutableListOf<ExtractedOfferEntity>()
        val ineligibleIds = mutableListOf<String>()
        var resolvedSuppressedIds: Set<String>? = suppressedSmsIds

        for ((sms, decision) in decisions) {
            val isOfferCandidate =
                decision.phishingBanner == null &&
                    (decision.category == SmsCategory.PROMOTIONS || MessageLabel.OFFER in decision.labels)
            if (!isOfferCandidate) {
                ineligibleIds += sms.messageId
                continue
            }
            val suppressedIds =
                resolvedSuppressedIds
                    ?: passbookRepository.getSuppressedPassbookSmsIds().also { resolvedSuppressedIds = it }
            if (sms.messageId in suppressedIds) {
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

    /**
     * Batch-applies user Move decisions for multiple anchor messages inside a single Room
     * transaction, committing overrides or scoped rules and clearing superseded single-message
     * overrides atomically.
     */
    suspend fun applyMoveDecisions(
        anchorMessages: List<IncomingSms>,
        targetCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): List<ScopedMoveRule> =
        withContext(ioDispatcher) {
            if (anchorMessages.isEmpty()) return@withContext emptyList()
            if (scope == RuleScope.JUST_THIS_MESSAGE) {
                val overrides =
                    anchorMessages.map { anchorSms ->
                        SingleMessageOverrideEntity.fromModel(
                            SingleMessageOverride(
                                messageId = anchorSms.messageId,
                                targetCategory = targetCategory,
                                customFolderName = customFolderName,
                                updatedAtEpochMs = nowEpochMs,
                            ),
                        )
                    }
                database.withTransaction {
                    database.singleMessageOverrideDao().upsertOverrides(overrides)
                }
                return@withContext emptyList()
            }

            val rules =
                anchorMessages.map { anchorSms ->
                    val baselineDecision = scorer.classify(anchorSms)
                    val header = TraiHeaderParser.parse(anchorSms.sender)
                    val templateHash = SmsTemplateNormalizer.computeTemplateHash(anchorSms.body)
                    val ruleId = "rule_${scope.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"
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
                }
            val ruleEntities = rules.map { ScopedMoveRuleEntity.fromModel(it) }
            val messageIds = anchorMessages.map { it.messageId }
            database.withTransaction {
                database.scopedMoveRuleDao().upsertRules(ruleEntities)
                database.singleMessageOverrideDao().deleteByMessageIdsChunked(messageIds)
            }
            rules
        }

    /**
     * Persists non-spam rescue overrides ([SmsCategory.PERSONAL]) and refreshes
     * [ClassificationAuditEntity] rows for messages rescued by the user via "Not spam".
     */
    suspend fun persistNotSpamMessageRescues(
        rescuedMessages: List<EvaluatedSmsMessage>,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        if (rescuedMessages.isEmpty()) return@withContext
        val overrides =
            rescuedMessages.map { item ->
                SingleMessageOverrideEntity.fromModel(
                    SingleMessageOverride(
                        messageId = item.sms.messageId,
                        targetCategory = SmsCategory.PERSONAL,
                        customFolderName = null,
                        updatedAtEpochMs = nowEpochMs,
                    ),
                )
            }
        val audits =
            rescuedMessages.map { item ->
                val rescuedDecision =
                    item.decision.copy(
                        category = SmsCategory.PERSONAL,
                        phishingBanner = null,
                        customFolderName = null,
                    )
                ClassificationAuditEntity.fromDecision(
                    decision = rescuedDecision,
                    evaluatedAtEpochMs = nowEpochMs,
                )
            }
        database.withTransaction {
            database.singleMessageOverrideDao().upsertOverrides(overrides)
            database.classificationAuditDao().upsertAll(audits)
        }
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

    suspend fun evaluateBatchWithPersistedRules(
        messages: List<IncomingSms>,
        outboundMessageIds: Set<String> = emptySet(),
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Map<String, ClassificationDecision> =
        withContext(ioDispatcher) {
            if (messages.isEmpty()) return@withContext emptyMap()
            val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
            val overrides = loadOverridesForMessages(messages)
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
                                enrichmentPipeline.sanitizeOutboundDecision(base)
                            } else {
                                enrichmentPipeline.enrichDecision(sms, base)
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
            enrichmentPipeline.persistEnrichedEvaluationArtifacts(
                enrichedDecisions = enrichedAuditDecisions,
                scamFlaggedIds = scamFlaggedIds,
                nowEpochMs = nowEpochMs,
            )
            result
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

    private suspend fun loadOverridesForMessages(
        messages: List<IncomingSms>,
    ): Map<String, com.mysmsapp.privatesms.core.model.SingleMessageOverride> {
        val ids = messages.map { it.messageId }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        val dao = database.singleMessageOverrideDao()
        val result = HashMap<String, com.mysmsapp.privatesms.core.model.SingleMessageOverride>()
        for (chunk in ids.chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            for (entity in dao.getByMessageIds(chunk)) {
                result[entity.messageId] = entity.toModel()
            }
        }
        return result
    }

    companion object {
        private const val OVERRIDE_LOOKUP_CHUNK_SIZE = 500
    }
}
