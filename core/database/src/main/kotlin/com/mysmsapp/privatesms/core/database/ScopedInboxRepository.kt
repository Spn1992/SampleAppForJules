package com.mysmsapp.privatesms.core.database

import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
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
import com.mysmsapp.privatesms.intelligence.rules.CompiledKeywordRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import com.mysmsapp.privatesms.intelligence.rules.KeywordRuleMatchSpec
import com.mysmsapp.privatesms.intelligence.rules.KeywordSortingRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.Locale
import java.util.UUID

data class EvaluatedSmsMessage(
    val sms: IncomingSms,
    val decision: ClassificationDecision,
    val financialTransaction: FinancialTransaction?,
)

/**
 * Match strategy for [KeywordRematerializationSpec], mirroring [KeywordMatchMode] without
 * leaking `:intelligence:rules` across module boundaries.
 */
enum class KeywordRematerializationMatchMode {
    CONTAINS,
    WHOLE_WORD,
    ;

    internal fun toRuleMatchMode(): KeywordMatchMode =
        when (this) {
            CONTAINS -> KeywordMatchMode.CONTAINS
            WHOLE_WORD -> KeywordMatchMode.WHOLE_WORD
        }
}

/**
 * Candidate filter specification for keyword-rule rematerialization.
 *
 * Raw keyword patterns are never logged.
 */
data class KeywordRematerializationSpec(
    val ruleId: String,
    val keyword: String,
    val matchMode: KeywordRematerializationMatchMode,
)

/**
 * Coordinates deterministic SMS scoring, scoped user Move rules, Passbook ledger gating,
 * and privacy-safe persistence in Room/SQLCipher.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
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
                persistSingleMessageMoves(
                    anchorMessages = listOf(anchorSms),
                    targetCategory = targetCategory,
                    customFolderName = customFolderName,
                    nowEpochMs = nowEpochMs,
                )
                return@withContext null
            }

            val rule =
                buildScopedMoveRule(
                    anchorSms = anchorSms,
                    targetCategory = targetCategory,
                    scope = scope,
                    customFolderName = customFolderName,
                    existingRuleIdToUpdate = existingRuleIdToUpdate,
                    nowEpochMs = nowEpochMs,
                )
            val anchorAudit =
                materializeScopedAnchorAudits(
                    anchorMessages = listOf(anchorSms),
                    newRules = listOf(rule),
                    nowEpochMs = nowEpochMs,
                )
            database.withTransaction {
                database.scopedMoveRuleDao().upsertRule(ScopedMoveRuleEntity.fromModel(rule))
                // Clear any single-message override so the scoped rule cleanly governs this message too
                database.singleMessageOverrideDao().deleteByMessageId(anchorSms.messageId)
                database.classificationAuditDao().upsertAll(anchorAudit)
            }
            rematerializeEffectiveCategories(
                targetNormalizedSenders = setOf(rule.normalizedSender),
                nowEpochMs = nowEpochMs,
            )
            rule
        }

    /**
     * Batch-applies user Move decisions for multiple anchor messages inside a single Room
     * transaction, committing overrides or scoped rules, clearing superseded single-message
     * overrides, and persisting effective [ClassificationAuditEntity] rows atomically.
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
                persistSingleMessageMoves(
                    anchorMessages = anchorMessages,
                    targetCategory = targetCategory,
                    customFolderName = customFolderName,
                    nowEpochMs = nowEpochMs,
                )
                return@withContext emptyList()
            }

            val rules =
                anchorMessages.map { anchorSms ->
                    buildScopedMoveRule(
                        anchorSms = anchorSms,
                        targetCategory = targetCategory,
                        scope = scope,
                        customFolderName = customFolderName,
                        existingRuleIdToUpdate = null,
                        nowEpochMs = nowEpochMs,
                    )
                }
            val ruleEntities = rules.map { ScopedMoveRuleEntity.fromModel(it) }
            val messageIds = anchorMessages.map { it.messageId }
            val anchorAudits =
                materializeScopedAnchorAudits(
                    anchorMessages = anchorMessages,
                    newRules = rules,
                    nowEpochMs = nowEpochMs,
                )
            database.withTransaction {
                database.scopedMoveRuleDao().upsertRules(ruleEntities)
                database.singleMessageOverrideDao().deleteByMessageIdsChunked(messageIds)
                database.classificationAuditDao().upsertAll(anchorAudits)
            }
            rematerializeEffectiveCategories(
                targetNormalizedSenders = rules.mapTo(HashSet()) { it.normalizedSender },
                nowEpochMs = nowEpochMs,
            )
            rules
        }

    private suspend fun persistSingleMessageMoves(
        anchorMessages: List<IncomingSms>,
        targetCategory: SmsCategory,
        customFolderName: String?,
        nowEpochMs: Long,
    ) {
        val requestedOverrides =
            anchorMessages.associate { anchorSms ->
                anchorSms.messageId to
                    SingleMessageOverride(
                        messageId = anchorSms.messageId,
                        targetCategory = targetCategory,
                        customFolderName = customFolderName,
                        updatedAtEpochMs = nowEpochMs,
                    )
            }
        val materialized =
            materializeSingleMessageDecisions(
                messages = anchorMessages,
                overrides = requestedOverrides,
                nowEpochMs = nowEpochMs,
            )
        val effectiveOverrides =
            anchorMessages.zip(materialized) { anchorSms, (decision, _) ->
                SingleMessageOverrideEntity.fromModel(
                    SingleMessageOverride(
                        messageId = anchorSms.messageId,
                        targetCategory = decision.category,
                        customFolderName = decision.customFolderName,
                        updatedAtEpochMs = nowEpochMs,
                    ),
                )
            }
        val audits = materialized.map { it.second }
        database.withTransaction {
            database.singleMessageOverrideDao().upsertOverrides(effectiveOverrides)
            database.classificationAuditDao().upsertAll(audits)
        }
    }

    private fun buildScopedMoveRule(
        anchorSms: IncomingSms,
        targetCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String?,
        existingRuleIdToUpdate: String?,
        nowEpochMs: Long,
    ): ScopedMoveRule {
        val baselineDecision = scorer.classify(anchorSms)
        val header = TraiHeaderParser.parse(anchorSms.sender)
        val templateHash = SmsTemplateNormalizer.computeTemplateHash(anchorSms.body)
        val ruleId =
            existingRuleIdToUpdate
                ?: "rule_${scope.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"
        return ScopedMoveRule(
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

    suspend fun deleteScopedRule(
        ruleId: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val existingRule = database.scopedMoveRuleDao().getRuleById(ruleId)
        database.scopedMoveRuleDao().deleteRuleById(ruleId)
        if (existingRule != null) {
            rematerializeEffectiveCategories(
                targetNormalizedSenders = setOf(existingRule.normalizedSender),
                targetWinningRuleId = ruleId,
                nowEpochMs = nowEpochMs,
            )
        }
    }

    /**
     * Deletes a custom folder and cleans up all dependent `ScopedMoveRule` and
     * `SingleMessageOverride` rows targeting that folder name so no orphaned rules remain.
     */
    suspend fun deleteCustomFolderAndRules(
        folderId: String,
        folderDisplayName: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val trimmedName = folderDisplayName.trim()
        val affectedSenders =
            if (trimmedName.isNotEmpty()) {
                database
                    .scopedMoveRuleDao()
                    .getAllRules()
                    .filter { it.customFolderName.equals(trimmedName, ignoreCase = true) }
                    .mapTo(HashSet()) { it.normalizedSender }
            } else {
                emptySet()
            }
        if (trimmedName.isNotEmpty()) {
            database.scopedMoveRuleDao().deleteRulesByCustomFolderName(trimmedName)
            database.singleMessageOverrideDao().deleteByCustomFolderName(trimmedName)
            keywordSortingRuleDao.deleteByCustomFolderName(trimmedName)
        }
        database.customFolderDao().deleteFolderById(folderId)
        if (trimmedName.isNotEmpty()) {
            rematerializeEffectiveCategories(
                targetNormalizedSenders = affectedSenders.takeIf { it.isNotEmpty() },
                targetCustomFolderName = trimmedName,
                nowEpochMs = nowEpochMs,
            )
        }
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
                    normalizedName = cleaned.lowercase(Locale.US),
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
                val affectedSenders =
                    database
                        .scopedMoveRuleDao()
                        .getAllRules()
                        .filter { it.customFolderName.equals(cleaned, ignoreCase = true) }
                        .mapTo(HashSet()) { it.normalizedSender }
                rematerializeEffectiveCategories(
                    targetNormalizedSenders = affectedSenders.takeIf { it.isNotEmpty() },
                    targetCustomFolderName = folder.displayName,
                    nowEpochMs = nowEpochMs,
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
            val existingAuditsById = loadAuditRecordsForMessages(messages)
            val batchDecisions =
                scorer.classifyBatch(
                    messages = messages,
                    scopedRules = rules,
                    singleMessageOverrides = overrides,
                    keywordRules = keywordRules,
                    includeTemplateHash = false,
                )
            val auditDecisionsToPersist = ArrayList<ClassificationDecision>()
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
                        val existingAudit = existingAuditsById[sms.messageId]
                        val categoryOrFolderChanged =
                            existingAudit == null ||
                                existingAudit.category != enriched.category.name ||
                                existingAudit.customFolderName != enriched.customFolderName
                        if (enriched !== base || categoryOrFolderChanged) {
                            auditDecisionsToPersist += enriched
                        }
                        if (enriched !== base && enriched.phishingBanner != null) {
                            scamFlaggedIds += sms.messageId
                        }
                    }
                }
            enrichmentPipeline.persistEnrichedEvaluationArtifacts(
                enrichedDecisions = auditDecisionsToPersist,
                scamFlaggedIds = scamFlaggedIds,
                nowEpochMs = nowEpochMs,
            )
            result
        }

    /**
     * Re-materializes `classification_audit_records` off the main thread in bounded batches using
     * the authoritative [JointSmsScorer] precedence and safety guards.
     */
    @Suppress("LongParameterList")
    suspend fun rematerializeEffectiveCategories(
        targetNormalizedSenders: Set<String>? = null,
        targetCustomFolderName: String? = null,
        targetWinningRuleId: String? = null,
        targetWinningRuleIds: Set<String>? = null,
        targetKeywordSpecs: List<KeywordRematerializationSpec>? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Int =
        withContext(ioDispatcher) {
            val filter =
                buildRematerializationFilter(
                    targetNormalizedSenders = targetNormalizedSenders,
                    targetCustomFolderName = targetCustomFolderName,
                    targetWinningRuleId = targetWinningRuleId,
                    targetWinningRuleIds = targetWinningRuleIds,
                    targetKeywordSpecs = targetKeywordSpecs,
                )
            val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
            val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }
            if (filter.isKeywordOrRuleScopedOnly) {
                var updatedCount = 0
                filter.targetWinningRuleIds?.let { winningIds ->
                    updatedCount += rematerializeByWinningRuleIds(winningIds, rules, keywordRules, nowEpochMs)
                }
                filter.targetKeywordSpecs?.let { specs ->
                    updatedCount += rematerializeByKeywordSpecs(specs, rules, keywordRules, nowEpochMs)
                }
                updatedCount
            } else {
                var updatedCount = 0
                updatedCount += rematerializeFromPassbookMeta(filter, rules, keywordRules, nowEpochMs)
                updatedCount += rematerializeFromProviderBackedMeta(filter, rules, keywordRules, nowEpochMs)
                updatedCount
            }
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

    private suspend fun materializeSingleMessageDecisions(
        messages: List<IncomingSms>,
        overrides: Map<String, SingleMessageOverride>,
        nowEpochMs: Long,
    ): List<Pair<ClassificationDecision, ClassificationAuditEntity>> {
        val batchDecisions =
            scorer.classifyBatch(
                messages = messages,
                scopedRules = emptyList(),
                singleMessageOverrides = overrides,
                keywordRules = emptyList(),
                includeTemplateHash = false,
            )
        return messages.zip(batchDecisions) { sms, base ->
            val enriched = enrichmentPipeline.enrichDecision(sms, base)
            enriched to ClassificationAuditEntity.fromDecision(enriched, nowEpochMs)
        }
    }

    private suspend fun materializeScopedAnchorAudits(
        anchorMessages: List<IncomingSms>,
        newRules: List<ScopedMoveRule>,
        nowEpochMs: Long,
    ): List<ClassificationAuditEntity> {
        val newById = newRules.associateBy { it.ruleId }
        val existingRules =
            database
                .scopedMoveRuleDao()
                .getAllRules()
                .map { it.toModel() }
                .filterNot { it.ruleId in newById }
        val effectiveRules = newRules + existingRules
        val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }
        val batchDecisions =
            scorer.classifyBatch(
                messages = anchorMessages,
                scopedRules = effectiveRules,
                singleMessageOverrides = emptyMap(),
                keywordRules = keywordRules,
                includeTemplateHash = false,
            )
        return anchorMessages.zip(batchDecisions) { sms, base ->
            val enriched = enrichmentPipeline.enrichDecision(sms, base)
            ClassificationAuditEntity.fromDecision(enriched, nowEpochMs)
        }
    }

    private suspend fun rematerializeByWinningRuleIds(
        winningRuleIds: Set<String>,
        rules: List<ScopedMoveRule>,
        keywordRules: List<KeywordRuleMatchSpec>,
        nowEpochMs: Long,
    ): Int {
        val boundedDao = database.boundedMessageQueryDao()
        val passbookDao = database.passbookDao()
        var updatedCount = 0
        for (ruleIdChunk in winningRuleIds.toList().chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            var afterMessageId = ""
            while (true) {
                val idPage =
                    boundedDao.getAuditMessageIdsByWinningRuleIdsPage(
                        winningRuleIds = ruleIdChunk,
                        afterMessageId = afterMessageId,
                        limit = REMATERIALIZATION_BATCH_SIZE,
                    )
                if (idPage.isEmpty()) break
                afterMessageId = idPage.last()
                val batch = loadMessagesByCanonicalIds(idPage, passbookDao, boundedDao)
                updatedCount += rematerializeBatch(batch, filter = null, rules, keywordRules, nowEpochMs)
                yield()
                if (idPage.size < REMATERIALIZATION_BATCH_SIZE) break
            }
        }
        return updatedCount
    }

    private suspend fun loadMessagesByCanonicalIds(
        canonicalIds: List<String>,
        passbookDao: PassbookDao,
        boundedDao: BoundedMessageQueryDao,
    ): List<IncomingSms> {
        val passbookRows = passbookDao.getSmsByIds(canonicalIds)
        val batch = ArrayList<IncomingSms>(canonicalIds.size)
        val foundInPassbook = HashSet<String>(passbookRows.size)
        for (row in passbookRows) {
            foundInPassbook += row.smsId
            batch += row.toIncomingSms()
        }
        val remainingProviderIds =
            canonicalIds.mapNotNull { id ->
                if (id in foundInPassbook || !id.startsWith(SMS_CANONICAL_PREFIX)) {
                    null
                } else {
                    id.removePrefix(SMS_CANONICAL_PREFIX).toLongOrNull()
                }
            }
        if (remainingProviderIds.isNotEmpty()) {
            val providerRows =
                boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(
                    protocol = MessageProtocol.SMS,
                    providerIds = remainingProviderIds,
                )
            for (row in providerRows) {
                row.toIncomingSmsOrNull()?.let { sms -> batch += sms }
            }
        }
        return batch.distinctBy { it.messageId }
    }

    private suspend fun rematerializeByKeywordSpecs(
        keywordSpecs: List<KeywordRematerializationSpec>,
        rules: List<ScopedMoveRule>,
        keywordRules: List<KeywordRuleMatchSpec>,
        nowEpochMs: Long,
    ): Int {
        val distinctSpecs =
            keywordSpecs.distinctBy { spec ->
                spec.keyword.trim().lowercase(Locale.ROOT) to spec.matchMode
            }
        var updatedCount = 0
        for (spec in distinctSpecs) {
            val specMatcher = compileSingleKeywordSpecMatcher(spec)
            if (specMatcher.isEmpty) continue
            updatedCount += rematerializePassbookByKeywordSpec(spec, specMatcher, rules, keywordRules, nowEpochMs)
            updatedCount += rematerializeProviderBackedByKeywordSpec(spec, specMatcher, rules, keywordRules, nowEpochMs)
        }
        return updatedCount
    }

    private suspend fun rematerializePassbookByKeywordSpec(
        spec: KeywordRematerializationSpec,
        specMatcher: CompiledKeywordRuleMatcher,
        rules: List<ScopedMoveRule>,
        keywordRules: List<KeywordRuleMatchSpec>,
        nowEpochMs: Long,
    ): Int {
        val trimmed = spec.keyword.trim()
        val boundedDao = database.boundedMessageQueryDao()
        val passbookDao = database.passbookDao()
        val useSqlLike = isSqlLikeCaseFoldSafe(trimmed)
        val likePattern = if (useSqlLike) buildEscapedLikeContainsPattern(trimmed) else ""
        var afterSmsId = ""
        var updatedCount = 0
        while (true) {
            val rows =
                if (useSqlLike) {
                    boundedDao.getPassbookSmsMatchingBodyPage(
                        likePattern = likePattern,
                        afterSmsId = afterSmsId,
                        limit = REMATERIALIZATION_BATCH_SIZE,
                    )
                } else {
                    val idPage = passbookDao.getSmsIdsPage(afterSmsId, REMATERIALIZATION_BATCH_SIZE)
                    if (idPage.isEmpty()) emptyList() else passbookDao.getSmsByIds(idPage)
                }
            if (rows.isEmpty()) break
            afterSmsId = rows.last().smsId
            val matchedBatch =
                rows.mapNotNull { row ->
                    val sms = row.toIncomingSms()
                    if (specMatcher.findFirstMatch(sms.body) != null) sms else null
                }
            updatedCount += rematerializeBatch(matchedBatch, filter = null, rules, keywordRules, nowEpochMs)
            yield()
            if (rows.size < REMATERIALIZATION_BATCH_SIZE) break
        }
        return updatedCount
    }

    private suspend fun rematerializeProviderBackedByKeywordSpec(
        spec: KeywordRematerializationSpec,
        specMatcher: CompiledKeywordRuleMatcher,
        rules: List<ScopedMoveRule>,
        keywordRules: List<KeywordRuleMatchSpec>,
        nowEpochMs: Long,
    ): Int {
        val trimmed = spec.keyword.trim()
        val boundedDao = database.boundedMessageQueryDao()
        val ftsQuery = buildFtsWholeWordQuery(spec)
        val likePattern =
            if (ftsQuery == null && isSqlLikeCaseFoldSafe(trimmed)) {
                buildEscapedLikeContainsPattern(trimmed)
            } else {
                null
            }
        var afterMetaId = 0L
        var updatedCount = 0
        while (true) {
            val rows =
                when {
                    ftsQuery != null ->
                        boundedDao.getProviderBackedSmsFtsPageExcludingPassbook(
                            ftsQuery = ftsQuery,
                            afterMessageMetaId = afterMetaId,
                            limit = REMATERIALIZATION_BATCH_SIZE,
                        )
                    likePattern != null ->
                        boundedDao.getProviderBackedSmsSubstringPageExcludingPassbook(
                            likePattern = likePattern,
                            afterMessageMetaId = afterMetaId,
                            limit = REMATERIALIZATION_BATCH_SIZE,
                        )
                    else ->
                        boundedDao.getProviderBackedSmsPageExcludingPassbook(
                            afterMessageMetaId = afterMetaId,
                            limit = REMATERIALIZATION_BATCH_SIZE,
                        )
                }
            if (rows.isEmpty()) break
            afterMetaId = rows.last().meta.messageMetaId
            val matchedBatch =
                rows
                    .mapNotNull { row ->
                        val sms = row.toIncomingSmsOrNull() ?: return@mapNotNull null
                        if (specMatcher.findFirstMatch(sms.body) != null) sms else null
                    }.distinctBy { it.messageId }
            updatedCount += rematerializeBatch(matchedBatch, filter = null, rules, keywordRules, nowEpochMs)
            yield()
            if (rows.size < REMATERIALIZATION_BATCH_SIZE) break
        }
        return updatedCount
    }

    private suspend fun rematerializeFromPassbookMeta(
        filter: RematerializationFilter,
        rules: List<ScopedMoveRule>,
        keywordRules: List<KeywordRuleMatchSpec>,
        nowEpochMs: Long,
    ): Int {
        val passbookDao = database.passbookDao()
        var afterSmsId = ""
        var updatedCount = 0
        while (true) {
            val idPage = passbookDao.getSmsIdsPage(afterSmsId, REMATERIALIZATION_BATCH_SIZE)
            if (idPage.isEmpty()) break
            afterSmsId = idPage.last()
            val batch = passbookDao.getSmsByIds(idPage).map { it.toIncomingSms() }
            updatedCount += rematerializeBatch(batch, filter, rules, keywordRules, nowEpochMs)
            yield()
            if (idPage.size < REMATERIALIZATION_BATCH_SIZE) break
        }
        return updatedCount
    }

    private suspend fun rematerializeFromProviderBackedMeta(
        filter: RematerializationFilter,
        rules: List<ScopedMoveRule>,
        keywordRules: List<KeywordRuleMatchSpec>,
        nowEpochMs: Long,
    ): Int {
        val boundedDao = database.boundedMessageQueryDao()
        var afterMetaId = 0L
        var updatedCount = 0
        while (true) {
            val metaPage =
                boundedDao.getProviderBackedSmsPageExcludingPassbook(
                    afterMessageMetaId = afterMetaId,
                    limit = REMATERIALIZATION_BATCH_SIZE,
                )
            if (metaPage.isEmpty()) break
            afterMetaId = metaPage.last().meta.messageMetaId
            val batch = metaPage.mapNotNull { it.toIncomingSmsOrNull() }.distinctBy { it.messageId }
            updatedCount += rematerializeBatch(batch, filter, rules, keywordRules, nowEpochMs)
            yield()
            if (metaPage.size < REMATERIALIZATION_BATCH_SIZE) break
        }
        return updatedCount
    }

    private suspend fun rematerializeBatch(
        batch: List<IncomingSms>,
        filter: RematerializationFilter?,
        rules: List<ScopedMoveRule>,
        keywordRules: List<KeywordRuleMatchSpec>,
        nowEpochMs: Long,
    ): Int {
        if (batch.isEmpty()) return 0
        val existingAudits = loadAuditRecordsForMessages(batch)
        val candidates =
            if (filter == null || filter.isBroad) {
                batch
            } else {
                batch.filter { sms -> filter.matches(sms, existingAudits[sms.messageId]) }
            }
        if (candidates.isEmpty()) return 0
        val overrides = loadOverridesForMessages(candidates)
        val decisions =
            scorer.classifyBatch(
                messages = candidates,
                scopedRules = rules,
                singleMessageOverrides = overrides,
                keywordRules = keywordRules,
                includeTemplateHash = false,
            )
        val auditsToUpsert = ArrayList<ClassificationAuditEntity>()
        for (index in candidates.indices) {
            val sms = candidates[index]
            val enriched = enrichmentPipeline.enrichDecision(sms, decisions[index])
            val existing = existingAudits[sms.messageId]
            val changed =
                existing == null ||
                    existing.category != enriched.category.name ||
                    existing.customFolderName != enriched.customFolderName ||
                    existing.winningRuleId != enriched.winningRuleId
            if (changed) {
                auditsToUpsert += ClassificationAuditEntity.fromDecision(enriched, nowEpochMs)
            }
        }
        if (auditsToUpsert.isNotEmpty()) {
            database.classificationAuditDao().upsertAll(auditsToUpsert)
        }
        return auditsToUpsert.size
    }

    private suspend fun loadAuditRecordsForMessages(messages: List<IncomingSms>): Map<String, ClassificationAuditEntity> {
        val ids = messages.map { it.messageId }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        return database
            .classificationAuditDao()
            .getByMessageIdsChunked(ids)
            .associateBy { it.messageId }
    }

    private fun buildRematerializationFilter(
        targetNormalizedSenders: Set<String>?,
        targetCustomFolderName: String?,
        targetWinningRuleId: String?,
        targetWinningRuleIds: Set<String>?,
        targetKeywordSpecs: List<KeywordRematerializationSpec>?,
    ): RematerializationFilter {
        val normalizedSenders =
            targetNormalizedSenders
                ?.map { it.uppercase(Locale.ROOT) }
                ?.toHashSet()
                ?.takeIf { it.isNotEmpty() }
        val customFolder = targetCustomFolderName?.trim()?.takeIf { it.isNotEmpty() }
        val validKeywordSpecs =
            targetKeywordSpecs
                ?.filter { KeywordRuleMatchSpec.isValidKeyword(it.keyword) }
                ?.takeIf { it.isNotEmpty() }
        val winningRuleIds =
            buildSet {
                targetWinningRuleId?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                targetWinningRuleIds?.forEach { id -> id.trim().takeIf { it.isNotEmpty() }?.let(::add) }
                targetKeywordSpecs?.forEach { spec ->
                    spec.ruleId
                        .trim()
                        .takeIf { it.isNotEmpty() }
                        ?.let(::add)
                }
            }.takeIf { it.isNotEmpty() }
        val compiledKeywordFilter =
            validKeywordSpecs?.let { specs ->
                KeywordSortingRuleMatcher.compile(
                    specs.mapIndexed { idx, spec ->
                        KeywordRuleMatchSpec(
                            ruleId = spec.ruleId.ifBlank { "kw_filter_$idx" },
                            keyword = spec.keyword.trim(),
                            targetCategory = SmsCategory.PERSONAL,
                            matchMode = spec.matchMode.toRuleMatchMode(),
                            isEnabled = true,
                        )
                    },
                )
            }
        return RematerializationFilter(
            targetNormalizedSenders = normalizedSenders,
            targetCustomFolderName = customFolder,
            targetWinningRuleIds = winningRuleIds,
            targetKeywordSpecs = validKeywordSpecs,
            compiledKeywordFilter = compiledKeywordFilter,
        )
    }

    private data class RematerializationFilter(
        val targetNormalizedSenders: Set<String>? = null,
        val targetCustomFolderName: String? = null,
        val targetWinningRuleIds: Set<String>? = null,
        val targetKeywordSpecs: List<KeywordRematerializationSpec>? = null,
        val compiledKeywordFilter: CompiledKeywordRuleMatcher? = null,
    ) {
        val isBroad: Boolean
            get() =
                targetNormalizedSenders == null &&
                    targetCustomFolderName == null &&
                    targetWinningRuleIds == null &&
                    targetKeywordSpecs == null

        val isKeywordOrRuleScopedOnly: Boolean
            get() =
                targetNormalizedSenders == null &&
                    targetCustomFolderName == null &&
                    (targetWinningRuleIds != null || targetKeywordSpecs != null)

        fun matches(
            sms: IncomingSms,
            existingAudit: ClassificationAuditEntity?,
        ): Boolean {
            val senderMatch =
                targetNormalizedSenders != null &&
                    TraiHeaderParser.parse(sms.sender).normalizedSender.uppercase(Locale.ROOT) in targetNormalizedSenders
            val folderMatch =
                targetCustomFolderName != null &&
                    existingAudit?.customFolderName.equals(targetCustomFolderName, ignoreCase = true)
            val ruleMatch =
                targetWinningRuleIds != null &&
                    existingAudit?.winningRuleId in targetWinningRuleIds
            val keywordMatch =
                compiledKeywordFilter != null &&
                    compiledKeywordFilter.findFirstMatch(sms.body) != null
            return senderMatch || folderMatch || ruleMatch || keywordMatch
        }
    }

    private fun SmsMessageMetaEntity.toIncomingSms(): IncomingSms =
        IncomingSms(
            messageId = smsId,
            sender = senderAddress,
            body = previewBody,
            timestampEpochMs = timestampEpochMillis,
            simSlot = simSlot,
        )

    private fun ProviderBackedSearchRow.toIncomingSmsOrNull(): IncomingSms? {
        val providerId = meta.providerMessageId ?: return null
        if (meta.protocol != MessageProtocol.SMS) return null
        return IncomingSms(
            messageId = "$SMS_CANONICAL_PREFIX$providerId",
            sender = meta.address,
            body = searchableBody ?: meta.previewSummary,
            timestampEpochMs = meta.timestampMillis,
            simSlot = meta.simSlot ?: 0,
        )
    }

    private suspend fun loadOverridesForMessages(messages: List<IncomingSms>): Map<String, SingleMessageOverride> {
        val ids = messages.map { it.messageId }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        val dao = database.singleMessageOverrideDao()
        val result = HashMap<String, SingleMessageOverride>()
        for (chunk in ids.chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            for (entity in dao.getByMessageIds(chunk)) {
                result[entity.messageId] = entity.toModel()
            }
        }
        return result
    }

    companion object {
        private const val OVERRIDE_LOOKUP_CHUNK_SIZE = 500
        private const val REMATERIALIZATION_BATCH_SIZE = 200
        private const val SMS_CANONICAL_PREFIX = "sms:"
        private const val ASCII_MAX_CODE = 0x7F

        private fun compileSingleKeywordSpecMatcher(spec: KeywordRematerializationSpec): CompiledKeywordRuleMatcher {
            val trimmed = spec.keyword.trim()
            if (!KeywordRuleMatchSpec.isValidKeyword(trimmed)) return CompiledKeywordRuleMatcher.EMPTY
            return KeywordSortingRuleMatcher.compile(
                listOf(
                    KeywordRuleMatchSpec(
                        ruleId = spec.ruleId.ifBlank { "kw_candidate" },
                        keyword = trimmed,
                        targetCategory = SmsCategory.PERSONAL,
                        matchMode = spec.matchMode.toRuleMatchMode(),
                        isEnabled = true,
                    ),
                ),
            )
        }

        /**
         * Builds a column-scoped FTS4 phrase query for `WHOLE_WORD` rules whose normalized tokens
         * are strictly ASCII alphanumeric separated by single spaces. Returns `null` for `CONTAINS`
         * rules or keywords containing punctuation, underscores, consecutive spaces, or non-ASCII
         * characters so callers fall back to bounded SQL substring filtering.
         */
        internal fun buildFtsWholeWordQuery(spec: KeywordRematerializationSpec): String? {
            if (spec.matchMode != KeywordRematerializationMatchMode.WHOLE_WORD) return null
            val trimmed = spec.keyword.trim()
            if (!KeywordRuleMatchSpec.isValidKeyword(trimmed)) return null
            var previousWasSpace = false
            for (ch in trimmed) {
                val isAsciiAlphaNum = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'
                if (isAsciiAlphaNum) {
                    previousWasSpace = false
                } else if (ch == ' ' && !previousWasSpace) {
                    previousWasSpace = true
                } else {
                    return null
                }
            }
            return "\"${trimmed.lowercase(Locale.ROOT)}\""
        }

        internal fun isSqlLikeCaseFoldSafe(trimmedKeyword: String): Boolean =
            trimmedKeyword.all { ch ->
                ch.code <= ASCII_MAX_CODE || ch.lowercaseChar() == ch.uppercaseChar()
            }

        internal fun buildEscapedLikeContainsPattern(trimmedKeyword: String): String =
            buildString(trimmedKeyword.length + 2) {
                append('%')
                for (ch in trimmedKeyword) {
                    if (ch == '\\' || ch == '%' || ch == '_') {
                        append('\\')
                    }
                    append(ch)
                }
                append('%')
            }
    }
}
